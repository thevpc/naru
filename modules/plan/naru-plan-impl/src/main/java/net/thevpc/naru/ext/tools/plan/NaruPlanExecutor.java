package net.thevpc.naru.ext.tools.plan;

import net.thevpc.naru.api.agent.NaruRole;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.mode.NaruPromptMode;
import net.thevpc.naru.api.mode.NaruPromptMode.ModeIntent;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.registry.NaruRegistry;
import net.thevpc.naru.api.spawn.NaruSpawnInherit;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.util.NBlankable;
import net.thevpc.nuts.util.NLiteral;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dispatches the active plan's runnable items as tasks and runs their validators.
 *
 * <p>The same dispatcher owns retries ({@code plan.maxAttempts}, default 3),
 * concurrency ({@code plan.maxConcurrency}, default 1), preemption on
 * deactivation/plan switch, and the two gated validators: a separate review task
 * for {@code MODEL_REVIEW} and a human input task for {@code USER_APPROVAL}.
 * Every state transition goes through {@link NaruPlanManagerImpl} so listeners
 * and fallback readiness rules stay authoritative.
 */
final class NaruPlanExecutor {

    enum Phase {
        EXECUTOR, REVIEW, APPROVAL
    }

    private static final class Run {
        final String planId;
        final String itemId;
        final long taskId;
        final Phase phase;

        Run(String planId, String itemId, long taskId, Phase phase) {
            this.planId = planId;
            this.itemId = itemId;
            this.taskId = taskId;
            this.phase = phase;
        }
    }

    private static final Pattern APPROVE_WORD = Pattern.compile("(?i)\\bapprov(?:e|ed)\\b");
    private static final Pattern REJECT_WORD = Pattern.compile("(?i)\\b(?:reject(?:ed)?|fail(?:ed)?)\\b");

    private final NaruSession session;
    private final NaruPlanManagerImpl plans;
    private final Object lock = new Object();
    private final Map<Long, Run> runsByTaskId = new LinkedHashMap<>();
    private final Map<String, Run> runsByItem = new HashMap<>();
    private final Set<Long> planTaskIds = new LinkedHashSet<>();

    private boolean closed;
    private boolean dispatching;
    private boolean dispatchAgain;
    private boolean armed;
    private String lastActivePlanId;
    private long hostTaskId = -1L;
    private List<String> hostTags = List.of();
    private NaruPromptMode hostMode;

    NaruPlanExecutor(NaruSession session, NaruPlanManagerImpl plans) {
        this.session = session;
        this.plans = plans;
        this.lastActivePlanId = plans.activePlanId();
    }

    // ── lifecycle hooks ─────────────────────────────────────────────────────

    void onSessionStart() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            armed = false;
            for (NaruTask t : session.tasks()) {
                if (isHostTask(t)) {
                    armed = true;
                    noteHost(t);
                    break;
                }
            }
            lastActivePlanId = plans.activePlanId();
        }
        dispatch();
    }

    void onModeChanged(NaruTask task, boolean wasExecuting, boolean isExecuting) {
        synchronized (lock) {
            if (closed) {
                return;
            }
            if (isExecuting) {
                armed = true;
                noteHost(task);
            } else if (wasExecuting) {
                boolean anyHost = false;
                for (NaruTask t : session.tasks()) {
                    if (isHostTask(t)) {
                        anyHost = true;
                        noteHost(t);
                        break;
                    }
                }
                if (!anyHost) {
                    armed = false;
                }
            }
        }
        dispatch();
    }

    /** Called from the plan manager's change listener. */
    void onPlansChanged() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            String active = plans.activePlanId();
            if (!Objects.equals(active, lastActivePlanId)) {
                String old = lastActivePlanId;
                lastActivePlanId = active;
                if (old != null) {
                    preemptPlan(old, active == null ? "plan deactivated" : "plan replaced");
                }
            }
        }
        dispatch();
    }

    void shutdown() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            List<Long> ids = new ArrayList<>(runsByTaskId.keySet());
            runsByTaskId.clear();
            runsByItem.clear();
            planTaskIds.clear();
            for (Long id : ids) {
                NaruTask t = session.findTask(id).orNull();
                if (t != null) {
                    try {
                        t.cancel("plan extension closed");
                    } catch (RuntimeException ignored) {
                    }
                }
            }
        }
    }

    // ── dispatch ────────────────────────────────────────────────────────────

    void dispatch() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            if (dispatching) {
                dispatchAgain = true;
                return;
            }
            dispatching = true;
            try {
                do {
                    dispatchAgain = false;
                    if (!session.isRunning()) {
                        break;
                    }
                    NaruPlan plan = plans.activePlan().orNull();
                    if (plan == null) {
                        break;
                    }
                    NaruTask host = findHostTask();
                    if (host != null) {
                        armed = true;
                        noteHost(host);
                    }
                    if (!armed && host == null) {
                        break;
                    }
                    if (plan.status() == NaruPlanStatus.COMPLETED) {
                        continue;
                    }
                    int max = configInt("plan.maxConcurrency", 1, 1);
                    int running = 0;
                    for (Run r : runsByTaskId.values()) {
                        if (r.phase == Phase.EXECUTOR) {
                            running++;
                        }
                    }
                    for (NaruPlanItem item : new ArrayList<>(plan.items())) {
                        if (running >= max) {
                            break;
                        }
                        if (item.status() != NaruPlanItemStatus.READY) {
                            continue;
                        }
                        String key = itemKey(plan.id(), item.id());
                        if (runsByItem.containsKey(key)) {
                            continue;
                        }
                        spawnExecutor(plan, item);
                        running++;
                    }
                } while (dispatchAgain);
            } finally {
                dispatching = false;
            }
        }
    }

    private void preemptPlan(String planId, String reason) {
        List<Run> runs = new ArrayList<>();
        for (Run r : runsByTaskId.values()) {
            if (planId.equals(r.planId)) {
                runs.add(r);
            }
        }
        NaruPlan plan = plans.findPlan(planId).orNull();
        for (Run r : runs) {
            runsByTaskId.remove(r.taskId);
            runsByItem.remove(itemKey(r.planId, r.itemId), r);
            planTaskIds.remove(r.taskId);
            NaruTask task = session.findTask(r.taskId).orNull();
            if (task != null) {
                try {
                    task.cancel(reason);
                } catch (RuntimeException ignored) {
                }
            }
            if (plan != null) {
                NaruPlanItem item = plan.item(r.itemId);
                if (item != null && !item.status().isTerminal()) {
                    item.setStatus(NaruPlanItemStatus.PENDING);
                    item.setTaskId(null);
                    if (item.attempts() > 0) {
                        item.setAttempts(item.attempts() - 1);
                    }
                    item.setNotes("interrupted: " + reason);
                    plan.touch();
                }
            }
        }
        if (plan != null && !runs.isEmpty()) {
            plans.recomputeAndFill(planId);
        }
    }

    // ── spawning ────────────────────────────────────────────────────────────

    private void spawnExecutor(NaruPlan plan, NaruPlanItem item) {
        List<String> statements = executorStatements(plan, item);
        String name = "plan:" + shortId(item.id());
        NaruTask task;
        try {
            task = session.newTask(specFor(name, statements, true));
        } catch (RuntimeException e) {
            plans.completeItem(plan.id(), item.id(), false,
                    "could not start executor task: " + safeMessage(e, "unknown error"));
            return;
        }
        Run run = new Run(plan.id(), item.id(), task.id(), Phase.EXECUTOR);
        runsByTaskId.put(task.id(), run);
        runsByItem.put(itemKey(plan.id(), item.id()), run);
        planTaskIds.add(task.id());
        item.setTaskId(task.id());
        int attemptNumber = item.attempts() + 1;
        item.incrementAttempts();
        task.setTaskEnv("planId", NElement.ofString(plan.id()));
        task.setTaskEnv("planItemId", NElement.ofString(item.id()));
        task.setTaskEnv("planAttempt", NElement.of(attemptNumber));
        plans.reportItem(plan.id(), item.id(), NaruPlanItemStatus.RUNNING, null);
        task.onComplete(t -> onTaskComplete(run, t));
        task.unhold();
    }

    private void startReview(NaruPlan plan, NaruPlanItem item, String output) {
        String note = NBlankable.isBlank(item.notes()) ? "awaiting model review" : item.notes();
        plans.reportItem(plan.id(), item.id(), NaruPlanItemStatus.VALIDATING, note);
        String prompt = "Review the result of this plan item and decide whether it satisfies the item.\n"
                + "Plan goal: " + nullToEmpty(plan.goal()) + "\n"
                + "Item: " + nullToEmpty(item.description()) + "\n\n"
                + "Executor result:\n" + truncate(output, 6000) + "\n\n"
                + "Reply with a single line starting with APPROVE or REJECT, followed by a short reason.";
        NaruTask task;
        try {
            task = session.newTask(specFor("plan:review:" + shortId(item.id()), List.of(prompt), false));
        } catch (RuntimeException e) {
            resetForRetry(plan, item, "could not start review task: " + safeMessage(e, "unknown error"));
            return;
        }
        Run run = new Run(plan.id(), item.id(), task.id(), Phase.REVIEW);
        runsByTaskId.put(task.id(), run);
        runsByItem.put(itemKey(plan.id(), item.id()), run);
        planTaskIds.add(task.id());
        item.setTaskId(task.id());
        task.onComplete(t -> onTaskComplete(run, t));
        task.unhold();
    }

    private void startApproval(NaruPlan plan, NaruPlanItem item, String output) {
        String note = NBlankable.isBlank(item.notes()) ? "awaiting user approval" : item.notes();
        plans.reportItem(plan.id(), item.id(), NaruPlanItemStatus.VALIDATING, note);
        String prompt = "Approve plan item " + shortId(item.id()) + " \"" + oneLine(item.description(), 200)
                + "\"? Result: " + oneLine(output, 1200)
                + " Reply yes to approve or no to reject.";
        String statement = "/input --var=plan_approval " + prompt.replace('\n', ' ').replace('\r', ' ');
        NaruTask task;
        try {
            task = session.newTask(specFor("plan:approval:" + shortId(item.id()), List.of(statement), false));
        } catch (RuntimeException e) {
            resetForRetry(plan, item, "could not start approval task: " + safeMessage(e, "unknown error"));
            return;
        }
        Run run = new Run(plan.id(), item.id(), task.id(), Phase.APPROVAL);
        runsByTaskId.put(task.id(), run);
        runsByItem.put(itemKey(plan.id(), item.id()), run);
        planTaskIds.add(task.id());
        item.setTaskId(task.id());
        task.onComplete(t -> onTaskComplete(run, t));
        task.unhold();
    }

    private NaruTaskSpec specFor(String name, List<String> statements, boolean withPlanTag) {
        NaruTaskSpec spec = NaruTaskSpec.of().name(name);
        if (statements != null && !statements.isEmpty()) {
            spec.statements(statements);
        }
        NaruTask host = findHostTask();
        if (host != null) {
            noteHost(host);
            spec.parentId(host.id());
            spec.inherit(NaruSpawnInherit.TAGS, NaruSpawnInherit.ENV, NaruSpawnInherit.LABELS);
            if (withPlanTag) {
                spec.addTags("plan");
            }
        } else {
            List<String> tags = new ArrayList<>(hostTags);
            if (withPlanTag) {
                tags.add("plan");
            }
            if (!tags.isEmpty()) {
                spec.toolTags(tags);
            }
            if (hostMode != null) {
                spec.promptMode(hostMode);
            } else {
                NaruPromptMode fallback = session.registry().mode("implement").orNull();
                if (fallback != null) {
                    spec.promptMode(fallback);
                }
            }
        }
        return spec;
    }

    // ── completion handling ─────────────────────────────────────────────────

    private void onTaskComplete(Run run, NaruTask task) {
        synchronized (lock) {
            Run removed = runsByTaskId.remove(run.taskId);
            planTaskIds.remove(run.taskId);
            if (removed == null) {
                return;
            }
            runsByItem.remove(itemKey(run.planId, run.itemId), run);
            if (closed) {
                return;
            }
            NaruPlan plan = plans.findPlan(run.planId).orNull();
            if (plan == null) {
                return;
            }
            NaruPlanItem item = plan.item(run.itemId);
            if (item == null) {
                return;
            }
            switch (run.phase) {
                case EXECUTOR -> handleExecutorComplete(plan, item, task);
                case REVIEW -> handleReviewComplete(plan, item, task);
                case APPROVAL -> handleApprovalComplete(plan, item, task);
            }
            if (!dispatching) {
                dispatch();
            } else {
                dispatchAgain = true;
            }
        }
    }

    private void handleExecutorComplete(NaruPlan plan, NaruPlanItem item, NaruTask task) {
        if (item.status() == NaruPlanItemStatus.BLOCKED
                || item.status() == NaruPlanItemStatus.DONE
                || item.status() == NaruPlanItemStatus.FAILED) {
            return;
        }
        if (!task.isSuccess()) {
            failAttempt(plan, item, "executor failed: " + taskFailure(task));
            return;
        }
        String output = taskOutput(task);
        switch (item.validator()) {
            case NONE -> plans.completeItem(plan.id(), item.id(), true, item.notes());
            case MODEL_REVIEW -> startReview(plan, item, output);
            case USER_APPROVAL -> startApproval(plan, item, output);
        }
    }

    private void handleReviewComplete(NaruPlan plan, NaruPlanItem item, NaruTask task) {
        if (item.status() == NaruPlanItemStatus.BLOCKED
                || item.status() == NaruPlanItemStatus.DONE
                || item.status() == NaruPlanItemStatus.FAILED) {
            return;
        }
        if (!task.isSuccess()) {
            failAttempt(plan, item, "review task failed: " + taskFailure(task));
            return;
        }
        String text = taskOutput(task);
        if (reviewApproves(text)) {
            plans.completeItem(plan.id(), item.id(), true, "approved: " + truncate(oneLine(text, 400), 400));
        } else {
            failAttempt(plan, item, "review rejected: " + truncate(oneLine(text, 500), 500));
        }
    }

    private void handleApprovalComplete(NaruPlan plan, NaruPlanItem item, NaruTask task) {
        if (item.status() == NaruPlanItemStatus.BLOCKED
                || item.status() == NaruPlanItemStatus.DONE
                || item.status() == NaruPlanItemStatus.FAILED) {
            return;
        }
        if (!task.isSuccess()) {
            failAttempt(plan, item, "approval request failed: " + taskFailure(task));
            return;
        }
        String answer = approvalAnswer(task);
        if (userApproves(answer)) {
            plans.completeItem(plan.id(), item.id(), true, "approved by user: " + truncate(oneLine(answer, 300), 300));
        } else {
            failAttempt(plan, item, "rejected by user: " + truncate(oneLine(answer, 300), 300));
        }
    }

    private void failAttempt(NaruPlan plan, NaruPlanItem item, String reason) {
        int attempts = Math.max(1, item.attempts());
        int max = configInt("plan.maxAttempts", 3, 1);
        if (attempts < max) {
            resetForRetry(plan, item, "attempt " + attempts + "/" + max + " failed: " + reason + "; retrying");
        } else {
            plans.completeItem(plan.id(), item.id(), false,
                    reason + " (max attempts " + max + " reached)");
        }
    }

    private void resetForRetry(NaruPlan plan, NaruPlanItem item, String note) {
        item.setTaskId(null);
        item.setStatus(NaruPlanItemStatus.PENDING);
        item.setNotes(note);
        plan.touch();
        plans.recomputeAndFill(plan.id());
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private NaruTask findHostTask() {
        long fg = session.foregroundTaskId();
        if (fg > 0) {
            NaruTask t = session.findTask(fg).orNull();
            if (isHostTask(t)) {
                return t;
            }
        }
        if (hostTaskId > 0) {
            NaruTask t = session.findTask(hostTaskId).orNull();
            if (isHostTask(t)) {
                return t;
            }
        }
        for (NaruTask t : session.tasks()) {
            if (isHostTask(t)) {
                return t;
            }
        }
        return null;
    }

    private boolean isHostTask(NaruTask t) {
        return t != null && !t.isCompleted() && !isPlanTask(t)
                && isExecutingMode(t.promptMode());
    }

    private boolean isPlanTask(NaruTask t) {
        return t != null && (planTaskIds.contains(t.id())
                || (t.name() != null && t.name().startsWith("plan:")));
    }

    private void noteHost(NaruTask t) {
        if (t == null || isPlanTask(t)) {
            return;
        }
        hostTaskId = t.id();
        try {
            hostTags = new ArrayList<>(t.findToolTagNames());
        } catch (RuntimeException ignored) {
            hostTags = List.of();
        }
        hostMode = t.promptMode();
    }

    private static boolean isExecutingMode(NaruPromptMode mode) {
        return mode != null && mode.modeIntent() == ModeIntent.EXECUTING;
    }

    private int configInt(String key, int fallback, int min) {
        try {
            NElement v = session.getSessionEnv(key).orNull();
            if (v == null) {
                v = session.getProjectEnv(key).orNull();
            }
            if (v == null) {
                String sys = System.getProperty(key);
                if (!NBlankable.isBlank(sys)) {
                    v = NElement.ofString(sys.trim());
                }
            }
            int parsed = v == null ? fallback : NLiteral.of(v).asInt().orElse(fallback);
            return Math.max(min, parsed);
        } catch (RuntimeException e) {
            return Math.max(min, fallback);
        }
    }

    private static List<String> executorStatements(NaruPlan plan, NaruPlanItem item) {
        String description = item.description() == null ? "" : item.description().strip();
        if (description.startsWith("/")) {
            return List.of(description.split("\\R"));
        }
        String prompt = "Execute plan item " + shortId(item.id()) + " of plan \""
                + oneLine(plan.goal(), 120) + "\"\n\n"
                + description
                + "\n\nWork only on this item. Report progress with plan_update. "
                + "Do not mark the item done yourself; finish the work and let validation decide.";
        return List.of(prompt);
    }

    private static String taskOutput(NaruTask task) {
        NElement v = task.value().orNull();
        if (v != null && !v.isNull()) {
            String s = v.isAnyString() ? v.asStringValue().orNull() : v.toString();
            if (!NBlankable.isBlank(s)) {
                return s;
            }
        }
        NaruMessage last = task.getLastResult();
        if (last != null && !NBlankable.isBlank(last.getFilteredContent())) {
            return last.getFilteredContent();
        }
        List<NaruMessage> history = task.history();
        for (int i = history.size() - 1; i >= 0; i--) {
            NaruMessage m = history.get(i);
            if (m.getRole() == NaruRole.assistant && !NBlankable.isBlank(m.getFilteredContent())) {
                return m.getFilteredContent();
            }
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            NaruMessage m = history.get(i);
            if (!NBlankable.isBlank(m.getFilteredContent())) {
                return m.getFilteredContent();
            }
        }
        String err = task.error().orNull();
        return err == null ? "" : err;
    }

    private static String approvalAnswer(NaruTask task) {
        NElement v = task.var("plan_approval").orNull();
        if (v != null && !v.isNull()) {
            String s = v.isAnyString() ? v.asStringValue().orNull() : v.toString();
            if (!NBlankable.isBlank(s)) {
                return s;
            }
        }
        return taskOutput(task);
    }

    private static boolean reviewApproves(String text) {
        String s = text == null ? "" : text;
        Matcher a = APPROVE_WORD.matcher(s);
        Matcher r = REJECT_WORD.matcher(s);
        int ai = a.find() ? a.start() : Integer.MAX_VALUE;
        int ri = r.find() ? r.start() : Integer.MAX_VALUE;
        return ai != Integer.MAX_VALUE && ai < ri;
    }

    private static boolean userApproves(String answer) {
        String s = answer == null ? "" : answer.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) {
            return false;
        }
        if (s.startsWith("yes") || s.startsWith("y ") || s.equals("y")
                || s.startsWith("approve") || s.startsWith("ok") || s.startsWith("allow")
                || s.startsWith("true")) {
            return true;
        }
        if (s.startsWith("no") || s.startsWith("n ") || s.equals("n")
                || s.startsWith("reject") || s.startsWith("deny") || s.startsWith("false")) {
            return false;
        }
        return s.contains("approve") && !s.contains("reject") && !s.contains("not approve");
    }

    private static String taskFailure(NaruTask task) {
        String error = task.error().orNull();
        if (!NBlankable.isBlank(error)) {
            return error;
        }
        return "status " + task.status().name().toLowerCase(Locale.ROOT);
    }

    private static String safeMessage(Throwable e, String fallback) {
        String m = e == null ? null : e.getMessage();
        return NBlankable.isBlank(m) ? fallback : m;
    }

    private static String itemKey(String planId, String itemId) {
        return planId + "/" + itemId;
    }

    private static String shortId(String id) {
        return id == null ? "" : id.substring(0, Math.min(8, id.length()));
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private static String oneLine(String s, int max) {
        if (s == null) {
            return "";
        }
        String flat = s.replaceAll("\\s+", " ").trim();
        return truncate(flat, max);
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        if (s.length() <= max) {
            return s;
        }
        return s.substring(0, Math.max(0, max - 3)) + "...";
    }
}
