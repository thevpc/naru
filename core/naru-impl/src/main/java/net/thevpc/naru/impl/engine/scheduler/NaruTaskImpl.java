package net.thevpc.naru.impl.engine.scheduler;

import net.thevpc.naru.api.agent.*;
import net.thevpc.naru.api.access.NaruActor;
import net.thevpc.naru.api.access.NaruAccessDecision;
import net.thevpc.naru.api.access.NaruAccessGuard;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruResource;
import net.thevpc.naru.api.mode.NaruPromptMode;
import net.thevpc.naru.api.model.*;
import net.thevpc.naru.api.registry.*;
import net.thevpc.naru.api.routine.NaruRoutine;
import net.thevpc.naru.api.routine.NaruStmtResult;
import net.thevpc.naru.api.routine.NaruTaskFrame;
import net.thevpc.naru.api.scheduler.*;
import net.thevpc.naru.api.stmt.NaruStatement;
import net.thevpc.naru.api.task.NaruTask;

import net.thevpc.naru.api.task.NaruTaskStackFrame;
import net.thevpc.naru.api.task.NaruTaskStackItem;
import net.thevpc.naru.api.util.NaruExprs;
import net.thevpc.naru.api.util.NaruUtils;
import net.thevpc.naru.impl.engine.AgentsInstructions;
import net.thevpc.naru.impl.engine.ExternalReferences;
import net.thevpc.naru.impl.engine.NaruSessionImpl;
import net.thevpc.naru.impl.engine.stmt.*;
import net.thevpc.naru.impl.engine.stmt.shared.NaruStatementHelper;
import net.thevpc.naru.impl.registry.NaruDirectiveCallContextImpl;
import net.thevpc.naru.impl.util.MarkdownWithHeader;
import net.thevpc.nuts.artifact.NId;
import net.thevpc.nuts.cmdline.NArg;
import net.thevpc.nuts.cmdline.NCmdLine;
import net.thevpc.nuts.core.NStoreKey;
import net.thevpc.nuts.elem.*;
import net.thevpc.nuts.expr.*;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.log.NMsgIntent;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.mon.NChronometer;
import net.thevpc.nuts.time.NDuration;
import net.thevpc.nuts.util.*;

import java.net.URL;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class NaruTaskImpl implements NaruTask, NaruTaskSchedulerView {

    /**
     * Version of the task element written by {@link #toElement()}.
     * <p>
     * 1 was the implicit version: neither the granted tag names nor the excluded
     * tool names were serialized, so a reloaded task started from the empty floor.
     * 2 writes {@code toolTags} and {@code excludedTools} as name arrays. The
     * loader reads both unconditionally and treats their absence as empty, so an
     * element written by an older version simply loads as version 1 did.
     * 3 adds {@code name} and {@code labels} (the user-defined budget labels).
     * Both are read unconditionally and default to absent/empty, so a version-2
     * element still loads.
     */
    public static final int TASK_SCHEMA_VERSION = 3;

    private long id;
    private String name;
    private long parentId;
    /**
     * User-defined budget labels. Descriptive key/value dimensions stamped on every model
     * call this task makes, distinct from the built-in labels the budget extension derives
     * (provider/model/session/user/task-*) and from tool tags ({@code taskToolTags}).
     * Persisted with the task so a reloaded task keeps its labels.
     */
    private final Map<String, String> userLabels = new LinkedHashMap<>();
    private final List<Function<NaruTask, NaruMessage>> systemHistory = new ArrayList<>();
    private final List<NaruMessage> history = new ArrayList<>();
    private final List<String> queuedMessages = new ArrayList<>();
    private java.util.function.Supplier<List<NaruMessage>> lazyHistoryLoader;
    private boolean historyLoaded = true;
    private final Set<String> taskToolTags = new TreeSet<>();
    private final Set<String> excludedTools = new TreeSet<>();
    /**
     * Set by {@link #kill()} so that a statement already executing can notice
     * the cancellation and bail out early. The scheduler only observes the
     * {@code KILLED} status between statements, so without this flag a long
     * running tool or model call has no way to know it is being cancelled.
     */
    private volatile boolean killRequested;
    /**
     * Set by {@link #interrupt()} -- a Ctrl+C while a response is streaming -- so
     * the stream stops at its next poll. The one thing it must not do is what
     * {@link #kill()} does: change the status. The statement ends the turn
     * normally afterwards and the task falls back to the prompt, so it stays
     * alive and stays tickable.
     */
    private volatile boolean interruptRequested;
    private NaruInputMode inputMode = NaruInputMode.LINE;
    /**
     * Raw lines being accumulated by a script-level "/buffer on ... /buffer off"
     * block (null when not buffering). Blank lines are preserved, and "/buffer
     * off" emits the joined lines as ONE model-prompt statement.
     */
    private List<String> pendingBuffer;
    private NPath workingDir;
    private int userQueriesCount;
    /**
     * Root directory of the project being worked on.
     */
    private NPath sessionDir;
    private NaruPromptMode promptMode;
    private NaruTaskMode taskMode = NaruTaskMode.BATCH;
    private boolean conversation;
    private long version;
    private String terminationReason;
    private final List<NElement> lifecycleLog = new ArrayList<>();
    private volatile NaruTaskStatus status = NaruTaskStatus.READY;
    /**
     * multi line REPL buffer
     */
    private String inputBuffer = "";
    private NaruMessage lastResult;
    /**
     * result pushed by RETURN stmt
     */
    private NElement returnResult;
    private boolean held;
    private NaruEventFilter eventFilter;
    private final Stack<NaruTaskFrameImpl> frames = new Stack<>();
    private final NaruSession session;
    private Instant creationDate;
    private Instant modificationDate;
    private NaruModelConfig model;
    /**
     * Spawn-time string hint ({@code spec.model()} or the policy model); resolved lazily.
     */
    private String modelHint;
    /**
     * The hint's resolution, kept for this activation only: resolving it reads every
     * provider's catalog, which is network bound, and model() is called several times a turn.
     */
    private transient NaruModelConfig resolvedModelHint;
    /**
     * One-shot result and flag for the tools-capable best fit, so its warnings fire once.
     */
    private NaruModelConfig resolvedConfiguredModel;
    private boolean modelResolutionAttempted;
    private String extraContext;

    /**
     * Whether the last {@link #chat} already drew its answer live. Read by the
     * statement that made the call so it does not print it again; see
     * {@link #isResponseStreamed()}.
     */
    private boolean responseStreamed;
    /**
     * Whether the last {@link #chat} drew that model's reasoning live as well. The answer and the
     * reasoning are separate channels and a stream can carry one without the other, so a single
     * flag would either re-print a thought the reader already watched or drop the reasoning of a
     * batch response entirely.
     */
    private boolean reasoningStreamed;
    private final List<NaruEvent> awaitReceived = new ArrayList<>();
    private final Map<String, NaruEventSubscription> eventSubscriptions = new ConcurrentHashMap<>();
    private final Map<String, NOptional<NElement>> env = new ConcurrentHashMap<>();
    private final Map<String, String> eventHooks = new ConcurrentHashMap<>();
    private final Semaphore stepPermit = new Semaphore(0);
    private NaruSchedulerMode schedulerMode = NaruSchedulerMode.AUTO;
    private final List<String> linesDelivered = new ArrayList<>();
    private final List<List<String>> linesDeliveredImages = new ArrayList<>();
    private List<String> lastConsumedInputImages = List.of();
    private final Set<String> deliveredInputKeys = new LinkedHashSet<>();
    private NMsg pendingPrompt;
    private NaruIncrementalStmt pendingStatement;
    private final NaruTaskInboxImpl inbox;
    private NaruStatement doing;
    /**
     * The actor in effect for this task. Set at creation (parent's actor, or the
     * session's user) and swapped for the duration of a statement that carries a
     * creator of its own, then restored — see {@link #_exeRollableStmt}.
     */
    private volatile NaruActor currentActor;

    // ── completion ────────────────────────────────────────────────────────────
    // A task is its own handle on its own result, so it keeps the means of being waited on
    // rather than handing that to a separate wrapper that would have to outlive it. A task is
    // deregistered from its session the moment it ends, so this is the only place left that
    // can answer what happened.

    /**
     * Exit code key: the verdict a task's last statement published.
     */
    private static final String ENV_EXIT_CODE = "lastExitCode";
    /**
     * Error key: the message a task's last statement published.
     */
    private static final String ENV_ERROR = "lastError";
    /**
     * Result key: what the task last computed, and the fallback for {@link #value()}.
     */
    private static final String ENV_RESULT = "lastResult";

    private volatile CompletableFuture<NaruTask> completion = new CompletableFuture<>();
    private final List<Consumer<NaruTask>> completionCallbacks = new ArrayList<>();
    private final Object completionLock = new Object();
    private volatile Instant endTime;
    private volatile String frozenError;
    private volatile String cancelReason;

    // The outcome, frozen at the moment the task ended. A task stays reachable after it has been
    // deregistered, so these are the only record of what it produced; reading them straight out of
    // the environment would let a later write quietly rewrite history. Each is null (or 0, or an
    // empty map) until settleCompletion fills it in, which is what makes endTime the marker for
    // "the outcome is settled".
    private volatile NElement frozenValue;
    private volatile int frozenExitCode;
    private volatile Map<String, NElement> frozenVars;
    /**
     * Whether the outcome has been frozen and the callback list drained. Not the same question as
     * whether the future is done: a subscriber that arrives in between must be answered, and
     * only this flag says which way.
     */
    private volatile boolean outcomeSettled;

    public NaruTaskImpl(NElement element, NaruSession session) {
        this.session = session;
        this.inbox = new NaruTaskInboxImpl(this);
        load(element);
    }

    public NaruTaskImpl(long tid, long parentId, NaruSession session) {
        this.id = tid;
        this.inbox = new NaruTaskInboxImpl(this);
        this.parentId = parentId;
        this.session = session;
        this.creationDate = Instant.now();
        this.modificationDate = this.creationDate;
        this.held = true;
    }

    @Override
    public NaruTaskInbox inbox() {
        return inbox;
    }

    @Override
    public synchronized List<String> queuedMessages() {
        return List.copyOf(queuedMessages);
    }

    @Override
    public synchronized NaruTask queueMessage(String message) {
        if (message == null || message.isBlank())
            throw new IllegalArgumentException("queued message must not be blank");
        queuedMessages.add(message);
        fireChanged();
        return this;
    }

    @Override
    public synchronized NaruTask editQueuedMessage(int index, String message) {
        if (message == null || message.isBlank())
            throw new IllegalArgumentException("queued message must not be blank");
        queuedMessages.set(index, message);
        fireChanged();
        return this;
    }

    @Override
    public synchronized NaruTask deleteQueuedMessage(int index) {
        queuedMessages.remove(index);
        fireChanged();
        return this;
    }

    @Override
    public synchronized NaruTask mergeQueuedMessages(int first, int last) {
        if (first < 0 || last <= first || last >= queuedMessages.size())
            throw new IndexOutOfBoundsException("select at least two queued messages");
        String merged = String.join("\n\n", queuedMessages.subList(first, last + 1));
        queuedMessages.subList(first, last + 1).clear();
        queuedMessages.add(first, merged);
        fireChanged();
        return this;
    }

    @Override
    public synchronized String pollQueuedMessage() {
        if (queuedMessages.isEmpty()) return null;
        String next = queuedMessages.remove(0);
        fireChanged();
        return next;
    }

    @Override
    public NaruTaskMode taskMode() {
        return taskMode;
    }

    @Override
    public NaruTask taskMode(NaruTaskMode newMode) {
        if (isCompleted()) throw new IllegalStateException("task " + id() + " is terminated; use reactivateTask");
        NaruTaskMode next = newMode == null ? NaruTaskMode.BATCH : newMode;
        NaruTaskMode old = this.taskMode;
        if (old == next) return this;
        boolean promoted = next == NaruTaskMode.INTERACTIVE && !conversation;
        this.taskMode = next;
        if (next == NaruTaskMode.INTERACTIVE) conversation = true;
        lifecycleLog.add(NElement.ofObjectBuilder()
                .set("event", "mode-change").set("oldMode", old.name()).set("newMode", next.name())
                .set("at", Instant.now()).set("promotedToConversation", promoted).build());
        fireChanged();
        return this;
    }

    @Override
    public boolean isConversation() {
        return conversation;
    }

    @Override
    public long version() {
        return version;
    }

    public List<NElement> lifecycleLog() {
        return Collections.unmodifiableList(lifecycleLog);
    }

    public String terminationReason() {
        return terminationReason;
    }

    @Override
    public Instant creationTime() {
        return creationDate;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public NaruTask name(String newName) {
        this.name = newName;
        return this;
    }

    @Override
    public Map<String, String> labels() {
        return Collections.unmodifiableMap(userLabels);
    }

    @Override
    public NaruTask labels(Map<String, String> labels) {
        userLabels.clear();
        if (labels != null) {
            for (Map.Entry<String, String> e : labels.entrySet()) {
                setLabel(e.getKey(), e.getValue());
            }
        }
        return this;
    }

    @Override
    public NaruTask setLabel(String key, String value) {
        if (key != null && !key.isBlank() && value != null) {
            userLabels.put(key.trim(), value);
        }
        return this;
    }

    @Override
    public NaruTask removeLabel(String key) {
        if (key != null) {
            userLabels.remove(key.trim());
        }
        return this;
    }

    @Override
    public NaruTask clearLabels() {
        userLabels.clear();
        return this;
    }

    @Override
    public void requestInput(NMsg prompt) {
        this.pendingPrompt = prompt;
        status(NaruTaskStatus.BLOCKED_ON_INPUT);
        // Publish the pending request now rather than waiting for the scheduler's post-tick
        // requeue: a handle driver on another thread can observe BLOCKED_ON_INPUT/hibernate
        // in that gap and would otherwise report an empty pendingInputs list for a real question.
        if (session instanceof NaruSessionImpl impl && status == NaruTaskStatus.BLOCKED_ON_INPUT) {
            impl.onInputRequested(this);
        }
    }

    @Override
    public String consumeInput() {
        if (!linesDelivered.isEmpty()) {
            String line = linesDelivered.remove(0);
            lastConsumedInputImages = linesDeliveredImages.isEmpty()
                    ? List.of() : linesDeliveredImages.remove(0);
            return line;
        }
        lastConsumedInputImages = List.of();
        return null;
    }

    @Override
    public List<String> consumeInputImages() {
        List<String> out = lastConsumedInputImages == null ? List.of() : lastConsumedInputImages;
        lastConsumedInputImages = List.of();
        return out;
    }

    @Override
    public void deliverInput(String line) {
        deliverInput(line, List.of());
    }

    @Override
    public void deliverInput(String line, List<String> images) {
        this.linesDelivered.add(line);
        this.linesDeliveredImages.add(images == null ? List.of() : List.copyOf(images));
        this.pendingPrompt = null;
    }

    public void setLazyHistoryLoader(java.util.function.Supplier<List<NaruMessage>> loader) {
        this.lazyHistoryLoader = loader;
        this.historyLoaded = false;
    }

    public boolean isHistoryLoaded() {
        return historyLoaded;
    }

    /**
     * The history as it stands, without loading it: callers check {@link #isHistoryLoaded()}.
     * The messages are the task's own objects, which is what lets persistence recognise the
     * ones it already stored.
     */
    public List<NaruMessage> loadedHistorySnapshot() {
        return new ArrayList<>(history);
    }

    private void ensureHistoryLoaded() {
        if (historyLoaded) return;
        List<NaruMessage> loaded = lazyHistoryLoader == null ? List.of() : lazyHistoryLoader.get();
        history.clear();
        if (loaded != null) history.addAll(loaded);
        lazyHistoryLoader = null;
        historyLoaded = true;
    }

    /**
     * Returns false when this idempotency key was already consumed by the task.
     */
    public synchronized boolean claimInputKey(String key) {
        return key == null || deliveredInputKeys.add(key);
    }

    public synchronized boolean hasInputKey(String key) {
        return key != null && deliveredInputKeys.contains(key);
    }

    @Override
    public long parentId() {
        return parentId;
    }

    @Override
    public NaruTask kill() {
        killRequested = true;
        status(NaruTaskStatus.KILLED);
        return this;
    }

    @Override
    public boolean isKillRequested() {
        return killRequested;
    }

    @Override
    public NaruTask interrupt() {
        interruptRequested = true;
        return this;
    }

    @Override
    public boolean isInterruptRequested() {
        return interruptRequested;
    }


    @Override
    public NOptional<NaruTask> parent() {
        if (parentId > 0) {
            return session.findTask(parentId);
        }
        return NOptional.ofNamedEmpty(NMsg.ofC("parent task"));
    }

    @Override
    public NaruSchedulerMode schedulerMode() {
        return schedulerMode;
    }

    @Override
    public NaruTask schedulerMode(NaruSchedulerMode mode) {
        this.schedulerMode = mode == null ? NaruSchedulerMode.AUTO : mode;
        return this;
    }

    @Override
    public List<NaruTaskStackItem> stacktrace() {
        List<NaruTaskStackItem> all = new ArrayList<>();
        for (NaruTaskFrameImpl frame : frames) {
            String u = null;
            int index = -1;
            String routineName = null;
            if (!frames.isEmpty()) {
                if (frames.peek().todo.isEmpty()) {
                    u = "<empty>";
                } else {
                    NaruStatement uu = frames.peek().todo.get(0);
                    u = uu.toString();
                }
            } else {
                routineName = frame.runningRoutine();
                if (routineName == null) {
                    u = "<empty>";
                } else {
                    NaruRoutine r = session().routine(routineName, this, false).orNull();
                    index = frame.pc();
                    if (r != null) {
                        u = r.lineCommandAt(index);
                    } else {
                        u = "<line not found " + index + ">";
                    }
                }
            }
            all.add(new NaruTaskStackItem(
                    routineName,
                    index,
                    u
            ));
        }
        Collections.reverse(all);
        return all;
    }

    @Override
    public List<NaruTaskStackFrame> stackFrames() {
        List<NaruTaskStackFrame> all = new ArrayList<>();
        for (NaruTaskFrameImpl frame : frames) {
            String u = null;
            int index = -1;
            String routineName = null;
            Map<String, NElement> params = frame.params();
            Map<String, NElement> localVars = frame.params();
            if (!frames.isEmpty()) {
                if (frames.peek().todo.isEmpty()) {
                    u = "<empty>";
                } else {
                    NaruStatement uu = frames.peek().todo.get(0);
                    u = uu.toString();
                }
            } else {
                routineName = frame.runningRoutine();
                if (routineName == null) {
                    u = "<empty>";
                } else {
                    NaruRoutine r = session().routine(routineName, this, false).orNull();
                    index = frame.pc();
                    if (r != null) {
                        u = r.lineCommandAt(index);
                    } else {
                        u = "<line not found " + index + ">";
                    }
                }
            }
            params.putAll(frame.params());
            localVars.putAll(frame.localVars());
            all.add(new NaruTaskStackFrame(
                    routineName,
                    index,
                    u,
                    params,
                    localVars
            ));
        }
        Collections.reverse(all);
        return all;
    }

    @Override
    public NaruTask defaultAdvance(NaruStatement stmt) {
        if (stmt.injected()) {
            return this;
        }
        NaruTaskFrame c = frame();
        if (c != null) {
            if (!((NaruTaskFrameImpl) c).todo.isEmpty()) {
                return this;
            }
            String r = c.runningRoutine();
            if (!NBlankable.isBlank(r)) {
                NaruRoutine routine = session().routine(r, this, false).orNull();
                if (routine != null) {
                    int a = routine.nextPc(c.pc());
                    if (a < 0) {
                        popFrame();
                    } else {
                        frame().pc(a);
//                        String u = routine.lineCommandAt(a);
//                        if (u == null) {
//                            NaruStmtResult lr = frame().getLastResult();
//                            popFrame();
////                        } else {
////                            NaruStatement s = parseStatement(u).get();
////                            prependStatement(s.injected(true));
//                        }
                    }
                }
            }
        }
        return this;
    }

    @Override
    public List<NaruEvent> awaitReceived() {
        return awaitReceived;
    }

    public boolean isHeld() {
        return held;
    }

    public NaruTask held(boolean held) {
        this.held = held;
        this.fireChanged();
        if (!held) {
            ((NaruSchedulerImpl) session.scheduler()).onUnhold(id());
        }
        return this;
    }

    @Override
    public NaruTask hold() {
        held(true);
        return this;
    }

    @Override
    public NaruTask unhold() {
        held(false);
        return this;
    }

    @Override
    public Map<String, NaruEventSubscription> eventSubscriptions() {
        return eventSubscriptions;
    }

    public NaruEventFilter awaitFilter() {
        return eventFilter;
    }

    public NaruTaskImpl awaitFilter(NaruEventFilter eventFilter) {
        this.eventFilter = eventFilter;
        if (eventFilter != null) {
            switch (status) {
                case KILLED:
                case DONE:
                case FAILED: {
                    return this;
                }
                case READY:
                case RUNNING: {
                    status(NaruTaskStatus.BLOCKED_ON_EVENT);
                    break;
                }
                case BLOCKED_ON_EVENT:
                case BLOCKED_ON_INPUT: {
                    break;
                }

            }
        }
        return this;
    }

    @Override
    public NaruTaskStatus status() {
        return status;
    }

    public NaruTask fg() {
        session.foregroundTaskId(id());
        return this;
    }

    @Override
    public NaruTask bg() {
        if (session.foregroundTaskId() == id) {
            session.foregroundTaskId(-1);
        }
        return this;
    }

    public void doing(NaruStatement doing) {
        this.doing = doing;
    }

    @Override
    public NaruActor currentActor() {
        NaruActor a = currentActor;
        if (a != null) {
            return a;
        }
        // A task always has an actor: the parent's when it was spawned from one,
        // the session's user otherwise. This is a fallback for the window before a
        // newly created task has been seeded, and for a task reloaded from an old
        // saved state that predates actors.
        NaruTask parent = parentId >= 0 ? session.findTask(parentId).orNull() : null;
        return parent != null ? parent.currentActor() : session.userActor();
    }

    @Override
    public NaruTask currentActor(NaruActor actor) {
        this.currentActor = actor;
        return this;
    }

    public void status(NaruTaskStatus newStatus) {
        NaruTaskStatus oldStatus = status;
        // A terminal status is final. A task can be driven to one from more than one direction
        // at the same time -- cancelling it races the failure it was already heading for, and an
        // unanswered input request kills it on its own -- and without this the second one
        // re-ran onTerminated against a session that had already wound down and been stopped,
        // which threw out of the scheduler worker and left the run's result unset.
        if (isCompleted()) {
            if (newStatus != status) {
                addHistory(NaruMessage.engine(NMsg.ofC("[%s] ignoring status %s after %s", id(), newStatus, status).asDebug().withIntent(NMsgIntent.PROGRESS)));
            }
            return;
        }
        if (newStatus != status) {
            this.status = newStatus;
            if (newStatus.isCompleted()) {
                terminationReason = newStatus == NaruTaskStatus.DONE ? "done"
                        : newStatus == NaruTaskStatus.KILLED
                        ? (cancelReason == null ? "killed" : cancelReason)
                        : (envValue(ENV_ERROR) == null ? "failed" : NaruTaskConfig.toText(envValue(ENV_ERROR)));
            }
            switch (status) {
                case KILLED:
                case DONE:
                case FAILED: {
                    //frames.clear();
                    ((NaruSessionImpl) session).onTerminated(id());
                    break;
                }
            }
            if (
                    !(oldStatus == NaruTaskStatus.READY && newStatus == NaruTaskStatus.RUNNING)
                            && !(oldStatus == NaruTaskStatus.RUNNING && newStatus == NaruTaskStatus.READY)

            ) {
                addHistory(NaruMessage.engine(NMsg.ofC("[%s] status %s->%s", id(), oldStatus, newStatus).asDebug().withIntent(NMsgIntent.PROGRESS)));
            }
            this.fireChanged();
        }
        if (isCompleted()) {
            // settle last, so that everything published above -- deregistration, listeners,
            // the snapshot -- is in place before anyone waiting on this task is released
            settleCompletion();
        }
        ((NaruSessionImpl) session).onTaskStatusChanged(this, oldStatus, newStatus);
    }

    // ── completion and result ─────────────────────────────────────────────────

    public synchronized NaruTask reactivate(long expectedVersion) {
        if (!isCompleted()) return this;
        if (!conversation)
            throw new IllegalStateException("task " + id + " is not a conversation and cannot be reactivated");
        if (version != expectedVersion) throw new IllegalStateException("task " + id + " version conflict: expected "
                + expectedVersion + " but current version is " + version);
        ensureHistoryLoaded();
        int discardedDepth = Math.max(0, frames.size() - 1);
        int synthesized = repairInterruptedHistory();
        String previousReason = terminationReason;
        NaruTaskStatus old = status;
        NaruTaskMode oldMode = taskMode;
        frames.clear();
        frames.add(new NaruTaskFrameImpl());
        pendingStatement = null;
        doing = null;
        inputMode = NaruInputMode.LINE;
        inputBuffer = "";
        pendingPrompt = null;
        linesDelivered.clear();
        linesDeliveredImages.clear();
        lastConsumedInputImages = List.of();
        killRequested = false;
        interruptRequested = false;
        cancelReason = null;
        taskMode = NaruTaskMode.INTERACTIVE;
        conversation = true;
        status = NaruTaskStatus.READY;
        terminationReason = null;
        endTime = null;
        frozenError = null;
        frozenValue = null;
        frozenVars = null;
        frozenExitCode = 0;
        outcomeSettled = false;
        completion = new CompletableFuture<>();
        synchronized (completionLock) {
            completionCallbacks.clear();
        }
        lifecycleLog.add(NElement.ofObjectBuilder().set("event", "reactivated")
                .set("at", Instant.now()).set("previousTerminationReason", previousReason)
                .set("discardedFrameDepth", discardedDepth).set("synthesizedToolResults", synthesized)
                .set("oldStatus", old.name()).set("oldMode", oldMode.name()).build());
        fireChanged();
        return this;
    }

    private int repairInterruptedHistory() {
        List<NaruMessage> repaired = new ArrayList<>();
        Map<String, String> pending = new LinkedHashMap<>();
        int synthesized = 0;
        for (NaruMessage message : history) {
            if (message.getRole() == NaruRole.tool) {
                if (message.getToolCallId() != null) pending.remove(message.getToolCallId());
                repaired.add(message);
                continue;
            }
            if (!pending.isEmpty()) {
                for (Map.Entry<String, String> call : pending.entrySet()) {
                    repaired.add(NaruMessage.tool(call.getValue(), call.getKey(),
                            "Interrupted before the tool call completed; result synthesized during conversation reactivation."));
                    synthesized++;
                }
                pending.clear();
            }
            repaired.add(message);
            if (message.getRole() == NaruRole.assistant && message.hasToolCalls()) {
                for (NaruToolCall call : message.getToolCalls()) {
                    if (call.getId() != null)
                        pending.put(call.getId(), call.getName() == null ? "unknown" : call.getName());
                }
            }
        }
        for (Map.Entry<String, String> call : pending.entrySet()) {
            repaired.add(NaruMessage.tool(call.getValue(), call.getKey(),
                    "Interrupted before the tool call completed; result synthesized during conversation reactivation."));
            synthesized++;
        }
        if (synthesized > 0) {
            history.clear();
            history.addAll(repaired);
        }
        return synthesized;
    }

    @Override
    public NOptional<Instant> endTime() {
        return NOptional.of(endTime);
    }

    @Override
    public NOptional<NDuration> duration() {
        Instant end = endTime;
        if (end == null) {
            // a task still running has no duration to report, only an elapsed time
            return NOptional.ofEmpty(NMsg.ofC("task has not completed yet"));
        }
        return NOptional.of(NDuration.between(creationDate, end));
    }

    @Override
    public NOptional<String> error() {
        return NOptional.of(frozenError);
    }

    @Override
    public boolean isCompleted() {
        return status != null && status.isCompleted();
    }

    @Override
    public boolean isSuccess() {
        return status == NaruTaskStatus.DONE && frozenError == null && exitCode() == 0;
    }

    @Override
    public NOptional<NElement> value() {
        if (endTime != null) {
            return NOptional.of(frozenValue);
        }
        // an explicit /return is the script stating what it produced, so it wins; falling back
        // to the last result means a script that simply ends still reports what it computed
        NElement returned = returnResult;
        if (returned != null) {
            return NOptional.of(returned);
        }
        return NOptional.of(envValue(ENV_RESULT));
    }

    @Override
    public int exitCode() {
        if (endTime != null) {
            return frozenExitCode;
        }
        return computeExitCode();
    }

    private int computeExitCode() {
        // a killed task was interrupted whatever its last statement reported: lastExitCode is the
        // last directive's code, so a task stopped after a successful /print used to look clean
        if (status == NaruTaskStatus.KILLED) {
            return EXIT_INTERRUPTED;
        }
        Integer published = publishedExitCode();
        if (status == NaruTaskStatus.FAILED) {
            return published != null && published != 0 ? published : EXIT_FAILURE;
        }
        return published == null ? 0 : published;
    }

    /** The exit code the last statement published, or null when none did. */
    private Integer publishedExitCode() {
        NElement raw = envValue(ENV_EXIT_CODE);
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(raw.toString().trim());
        } catch (NumberFormatException e) {
            return EXIT_FAILURE;
        }
    }

    @Override
    public Map<String, NElement> vars() {
        Map<String, NElement> frozen = frozenVars;
        if (frozen != null) {
            return frozen;
        }
        return Collections.unmodifiableMap(getTaskEnv());
    }

    @Override
    public NaruTask throwIfFailed() {
        if (!isSuccess()) {
            throw new IllegalStateException("task " + id() + " did not succeed"
                    + (name() == null ? "" : " (" + name() + ")")
                    + ": status=" + status
                    + ", exitCode=" + exitCode()
                    + (frozenError == null ? "" : ", error=" + frozenError));
        }
        return this;
    }

    @Override
    public void await() {
        if (taskMode() == NaruTaskMode.INTERACTIVE) {
            // Not a timeout, and not a failure: this task is finished only when a host answers
            // it, so blocking here would wait on the host indefinitely. That is almost never
            // what the caller meant by awaiting an interactive task.
            throw new IllegalStateException("task " + id()
                    + " is INTERACTIVE and ends only when a host answers it, so an untimed await would never return; "
                    + "use await(Duration) to bound the wait, or drive the task by answering it");
        }
        awaitUnbounded();
    }

    @Override
    public boolean await(Duration timeout) {
        if (timeout == null) {
            throw new IllegalArgumentException("timeout is required");
        }
        if (timeout.isZero() || timeout.isNegative()) {
            // refused rather than passed on: the JDK would accept a zero or negative timeout
            // and turn it into a TimeoutException, so a caller asking to wait no time at all
            // would be told the task "timed out" instead of being told the request was wrong
            throw new IllegalArgumentException("timeout must be positive but was " + timeout);
        }
        try {
            // get is used rather than a timed get plus a settled check so that completion and
            // timeout are not two separate reads that can disagree
            completion.get(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
            return true;
        } catch (java.util.concurrent.TimeoutException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (java.util.concurrent.ExecutionException e) {
            // the future only ever completes normally; a failure is a result, not an exception
            return true;
        }
    }

    private void awaitUnbounded() {
        try {
            completion.join();
        } catch (java.util.concurrent.CancellationException e) {
            // settled as done
        }
    }

    @Override
    public void onComplete(Consumer<NaruTask> callback) {
        if (callback == null) {
            return;
        }
        boolean runNow;
        synchronized (completionLock) {
            // registering on a finished task runs the callback now rather than dropping it,
            // so a late subscriber is not quietly the one caller that never hears back
            runNow = outcomeSettled;
            if (!runNow) {
                completionCallbacks.add(callback);
            }
        }
        if (runNow) {
            dispatchCallback(callback);
        }
    }

    @Override
    public CompletableFuture<NaruTask> toFuture() {
        return completion;
    }

    @Override
    public NaruTask cancel(String reason) {
        // the first reason wins: killing the last task stops the session, and the stop cancels
        // its tasks again ("session stopped") before this one has frozen why it ended
        if (reason != null && this.cancelReason == null) {
            this.cancelReason = reason;
        }
        return kill();
    }

    /**
     * Freeze this task's outcome and release anyone waiting on it. Idempotent: the terminal
     * status guard in {@link #status()} already makes a second transition impossible, and this
     * guards the case where the task was never driven through {@code status()} at all.
     */
    private void settleCompletion() {
        if (outcomeSettled) {
            return;
        }
        // Read the outcome out of the environment before freezing it, and while that environment
        // is still the one current at the moment the task ended. The status is already terminal
        // by now, so the exit-code fallbacks below see the state they need.
        this.frozenError = deriveError();
        this.frozenValue = computeValue();
        this.frozenExitCode = computeExitCode();
        this.frozenVars = Collections.unmodifiableMap(getTaskEnv());
        this.endTime = Instant.now();
        List<Consumer<NaruTask>> due;
        synchronized (completionLock) {
            // Claiming the callbacks and marking the outcome settled have to be one step, and it
            // has to be this flag rather than whether the future happens to be done. A subscriber
            // arriving a moment later must be answered, and if it asked the future instead it
            // would be told "not yet" during exactly the window in which the list had already
            // been drained, so its callback would sit there forever.
            due = new ArrayList<>(completionCallbacks);
            completionCallbacks.clear();
            outcomeSettled = true;
        }
        // Completing outside the lock keeps user code attached to the future off it: a caller
        // doing task.toFuture().thenApply(...) would otherwise run that chain under the lock.
        completion.complete(this);
        for (Consumer<NaruTask> callback : due) {
            dispatchCallback(callback);
        }
    }

    private NElement computeValue() {
        NElement returned = returnResult;
        return returned != null ? returned : envValue(ENV_RESULT);
    }

    private String deriveError() {
        NElement raw = envValue(ENV_ERROR);
        if (raw !=null && raw.isAnyString()) {
            String stringValue = raw.asStringValue().orNull();
            return stringValue.isBlank() ? cancelReason : stringValue;
        }
        if (raw != null) {
            return raw.toString();
        }
        // a cancellation is an outcome, not a malfunction, so it is reported through the
        // reason the caller gave rather than as an error the task itself published
        return cancelReason;
    }

    /**
     * Read a task variable as the value it holds.
     * <p>
     * The environment is keyed to {@link NOptional} so that a variable can exist and be empty,
     * which is how a task can hold a variable explicitly set to nothing. Callers asking for a
     * value want the value, so the wrapper is unwrapped here rather than at every call site --
     * handing a caller an {@code Optional} where a result was promised would be a nasty
     * surprise to debug.
     */
    private NElement envValue(String key) {
        NOptional<NElement> v = env.get(key);
        return v == null ? null : v.orNull();
    }

    private void dispatchCallback(Consumer<NaruTask> callback) {
        try {
            Executor executor = ((NaruSessionImpl) session).runCallbackExecutor();
            executor.execute(() -> {
                try {
                    callback.accept(this);
                } catch (Exception e) {
                    // a subscriber that throws must not stop the others, nor make the task look
                    // as though it failed: it ran, and this is the subscriber's problem
                    addHistory(NaruMessage.engine(NMsg.ofC("onComplete callback threw for task %s: %s", id(), e).asDebug().withIntent(NMsgIntent.FAIL)));
                }
            });
        } catch (Exception e) {
            addHistory(NaruMessage.engine(NMsg.ofC("could not schedule onComplete callback for task %s: %s", id(), e).asDebug().withIntent(NMsgIntent.FAIL)));
        }
    }

    @Override
    public void reset() {
        ensureHistoryLoaded();
        history.clear();
        held = false;
        status = NaruTaskStatus.READY;
        killRequested = false;
        interruptRequested = false;
        userQueriesCount = 0;
        inputBuffer = "";
        lastResult = null;
        returnResult = null;
        frames.clear();
        env.clear();
        // O4: a reset returns the task to a runnable state, it is not a permission
        // wipe. The granted tags and the tool exclusions are standing decisions the
        // user or the spawn spec made, so they are deliberately kept (the oscillation
        // this fixes: reset() used to clear the tags but not the exclusions, leaving a
        // task that refused tools it no longer had any reason to see).
        ((NaruSessionImpl) session).fireChanged();
    }

    @Override
    public NElement toElement() {
        return toElement(true);
    }

    /**
     * The task without its history, exactly as {@link net.thevpc.naru.api.store.NaruTaskState#withoutHistory} would leave
     * {@link #toElement()}: a checkpoint compares and stores this on every message, and building
     * the history only to drop it cost the whole conversation each time.
     */
    public NElement toSkeletonElement() {
        return toElement(false);
    }

    private NElement toElement(boolean withHistory) {
        NObjectElementBuilder o = NObjectElementBuilder.of();
        o.set("schemaVersion", TASK_SCHEMA_VERSION);
        o.set("status", status.name());
        o.set("conversation", conversation);
        o.set("version", version);
        o.set("terminationReason", terminationReason);
        NArrayElementBuilder lifecycle = NArrayElementBuilder.of();
        for (NElement entry : lifecycleLog) lifecycle.add(entry);
        o.set("lifecycleLog", lifecycle.build());
        o.set("pendingPrompt", pendingPrompt == null ? null : pendingPrompt.toString());
        NArrayElementBuilder _deliveredLines = NArrayElementBuilder.of();
        for (String line : linesDelivered) _deliveredLines.add(line);
        o.set("deliveredLines", _deliveredLines.build());
        if (linesDeliveredImages.stream().anyMatch(x -> x != null && !x.isEmpty())) {
            NArrayElementBuilder _deliveredImages = NArrayElementBuilder.of();
            for (int i = 0; i < linesDelivered.size(); i++) {
                NArrayElementBuilder imgs = NArrayElementBuilder.of();
                List<String> list = i < linesDeliveredImages.size() ? linesDeliveredImages.get(i) : List.of();
                if (list != null) {
                    for (String image : list) imgs.add(image);
                }
                _deliveredImages.add(imgs.build());
            }
            o.set("deliveredInputImages", _deliveredImages.build());
        }
        NArrayElementBuilder _inputKeys = NArrayElementBuilder.of();
        for (String key : deliveredInputKeys) _inputKeys.add(key);
        o.set("deliveredInputKeys", _inputKeys.build());
        o.set("id", id());
        o.set("parentId", parentId());
        o.set("name", name);
        NObjectElementBuilder _labels = NObjectElementBuilder.of();
        for (Map.Entry<String, String> e : userLabels.entrySet()) {
            _labels.add(e.getKey(), NElement.ofString(e.getValue()));
        }
        o.set("labels", _labels.build());
        o.set("creationDate", NElement.ofInstant(creationDate));
        o.set("modificationDate", NElement.ofInstant(modificationDate));
        o.set("model", model == null ? null : model.toElement());
        // the spawn-time hint is resolved lazily, so a task saved before its first model call
        // holds no model yet: without the hint a reloaded task had no model at all
        o.set("modelHint", modelHint == null ? null : NElement.ofString(modelHint));
        o.set("sessionDir", NElement.ofString(sessionDir.toString()));
        o.set("workingDir", workingDir == null ? null : NElement.ofString(workingDir.toString()));
        o.set("userQueriesCount", userQueriesCount);
        // the granted tag names and the excluded tool names are the task's standing
        // permissions; without them a reload rebuilt a task that could see nothing it
        // had been granted and everything it had banned
        NArrayElementBuilder _toolTags = NArrayElementBuilder.of();
        for (String t : taskToolTags) {
            _toolTags.add(t);
        }
        NArrayElementBuilder _excludedTools = NArrayElementBuilder.of();
        for (String t : excludedTools) {
            _excludedTools.add(t);
        }
        o.set("toolTags", _toolTags.build());
        o.set("excludedTools", _excludedTools.build());

        o.set("extraContext", extraContext);
        o.set("lastResult", lastResult == null ? null : lastResult.toElement());
        o.set("inputMode", inputMode.name());
        o.set("taskMode", taskMode.name());
        o.set("inputBuffer", inputBuffer);
        NArrayElementBuilder queued = NArrayElementBuilder.of();
        synchronized (this) {
            for (String message : queuedMessages) queued.add(message);
        }
        o.set("queuedMessages", queued.build());
        NArrayElementBuilder _todos = NArrayElementBuilder.of();
        for (NaruTaskFrameImpl a : frames) {
            _todos.add(a.toElement());
        }
        NObjectElementBuilder _props = NObjectElementBuilder.of();
        for (Map.Entry<String, NOptional<NElement>> e : env.entrySet()) {
            _props.add(e.getKey(), NElement.of(e.getValue().orNull()));
        }
        if (withHistory) {
            NArrayElementBuilder _history = NArrayElementBuilder.of();
            for (NaruMessage a : history) {
                _history.add(a.toElement());
            }
            o.set("history", _history.build());
        }
        o.set("env", _props.build());
        o.set("frames", _todos.build());
        o.set("inbox", inbox.toElement());
        if (doing != null) {
            o.set("doing", doing.toElement());
        }
        if (currentActor != null) {
            o.set("actor", currentActor.toElement());
        }
        return o.build();
    }

    @Override
    public NaruTask load(NElement element) {
        NObjectElement o = element.asObject().get();
        this.userQueriesCount = o.getIntValue("userQueriesCount").orElse(0);
        String savedStatus = o.getStringValue("status").orElse(NaruTaskStatus.READY.name());
        try {
            this.status = NaruTaskStatus.valueOf(savedStatus);
            if (this.status == NaruTaskStatus.RUNNING) this.status = NaruTaskStatus.READY;
        } catch (IllegalArgumentException ignored) {
            this.status = NaruTaskStatus.READY;
        }
        String savedPrompt = o.getStringValue("pendingPrompt").orElse(null);
        this.pendingPrompt = savedPrompt == null ? null : NMsg.ofC("%s", savedPrompt);
        this.linesDelivered.clear();
        this.linesDeliveredImages.clear();
        NArrayElement deliveredLines = o.get("deliveredLines").flatMap(x -> x.isNull() ? null : x.asArray()).orNull();
        if (deliveredLines != null) for (NElement line : deliveredLines) {
            this.linesDelivered.add(line.asStringValue().orElse(""));
        }
        NArrayElement deliveredImages = o.get("deliveredInputImages").flatMap(x -> x.isNull() ? null : x.asArray()).orNull();
        if (deliveredImages != null) {
            for (int i = 0; i < deliveredImages.size(); i++) {
                List<String> imgs = new ArrayList<>();
                NElement item = deliveredImages.get(i).orNull();
                if (item != null && item.isAnyArray()) {
                    for (NElement img : item.asArray().get()) {
                        img.asStringValue().ifPresent(imgs::add);
                    }
                }
                this.linesDeliveredImages.add(imgs);
            }
        }
        while (this.linesDeliveredImages.size() < this.linesDelivered.size()) {
            this.linesDeliveredImages.add(List.of());
        }
        this.lastConsumedInputImages = List.of();
        this.deliveredInputKeys.clear();
        NArrayElement inputKeys = o.get("deliveredInputKeys").flatMap(x -> x.isNull() ? null : x.asArray()).orNull();
        if (inputKeys != null)
            for (NElement key : inputKeys) key.asStringValue().ifPresent(this.deliveredInputKeys::add);
        String savedMode = o.getStringValue("taskMode").orElse(NaruTaskMode.BATCH.name());
        try {
            this.taskMode = NaruTaskMode.valueOf(savedMode);
        } catch (IllegalArgumentException ignored) {
            this.taskMode = NaruTaskMode.BATCH;
        }
        this.conversation = o.getBooleanValue("conversation").orElse(this.taskMode == NaruTaskMode.INTERACTIVE);
        this.version = o.getLongValue("version").orElse(0L);
        this.terminationReason = o.getStringValue("terminationReason").orNull();
        lifecycleLog.clear();
        NArrayElement lifecycle = o.get("lifecycleLog").flatMap(x -> x.isNull() ? null : x.asArray()).orNull();
        if (lifecycle != null) for (NElement entry : lifecycle) lifecycleLog.add(entry);
        this.id = o.getLongValue("id").orElse(1L);
        this.parentId = o.getLongValue("parentId").orElse(-1L);
        this.name = o.getStringValue("name").orNull();
        this.userLabels.clear();
        NObjectElement labels1 = o.get("labels").flatMap(x -> x.isNull() ? null : x.asObject()).orNull();
        if (labels1 != null) {
            for (NPairElement nElement : labels1.namedPairs()) {
                String k = nElement.key().asStringValue().orNull();
                String v = nElement.value().asStringValue().orNull();
                if (k != null && !k.isBlank() && v != null) {
                    userLabels.put(k.trim(), v);
                }
            }
        }
        this.creationDate = NUtils.firstNonNull(o.getInstantValue("creationDate").orElse(null), Instant.now());
        this.modificationDate = NUtils.firstNonNull(o.getInstantValue("modificationDate").orElse(null), creationDate);
        NElement mv = o.get("model").orElse(null);
        this.model = mv == null || mv.isNull() ? null : new NaruModelConfig(mv);
        this.modelHint = o.getStringValue("modelHint").orElse(this.modelHint);
        this.extraContext = o.getStringValue("extraContext").orElse(null);
        this.sessionDir = o.getStringValue("sessionDir").map(x -> NPath.of(x)).orElse(sessionDir);
        this.workingDir = o.getStringValue("workingDir").map(x -> NPath.of(x)).orElse(workingDir);
        this.lastResult = o.get("lastResult").map(x -> NaruMessage.of(x)).orNull();
        this.inputMode = o.get("inputMode").map(x -> NaruInputMode.parse(x).orElse(NaruInputMode.LINE)).orNull();
        // Granted tags and exclusions come back by name. This is deliberately not
        // addToolTag(..): that resolves through findAvailableTag(..).get() and throws on an
        // unknown tag, which would make an element mentioning a tag whose provider is no
        // longer installed impossible to load. The name is kept -- so it still round-trips
        // and is not silently dropped -- and an unknown tag warns below.
        this.taskToolTags.clear();
        NArrayElement toolTags1 = o.get("toolTags").flatMap(x -> x.isNull() ? null : x.asArray()).orNull();
        if (toolTags1 != null) {
            for (NElement nElement : toolTags1) {
                String t = nElement.asStringValue().orNull();
                if (!NBlankable.isBlank(t)) {
                    this.taskToolTags.add(NNameFormat.LOWER_KEBAB_CASE.format(t.trim()));
                }
            }
        }
        this.excludedTools.clear();
        NArrayElement excludedTools1 = o.get("excludedTools").flatMap(x -> x.isNull() ? null : x.asArray()).orNull();
        if (excludedTools1 != null) {
            for (NElement nElement : excludedTools1) {
                String t = nElement.asStringValue().orNull();
                if (!NBlankable.isBlank(t)) {
                    this.excludedTools.add(t.trim());
                }
            }
        }
        warnOnUnknownTaskToolTags();
        this.inputBuffer = "";
        queuedMessages.clear();
        NArrayElement queued = o.get("queuedMessages").flatMap(x -> x.isNull() ? null : x.asArray()).orNull();
        if (queued != null) for (NElement item : queued) item.asStringValue().ifPresent(queuedMessages::add);
        NOptional<NElement> ibe = o.get("inputBuffer");
        if (ibe.isPresent() && ibe.get().isAnyStringOrName()) {
            this.inputBuffer = ibe.get().asStringValue().get();
        }
        NArrayElement todo1 = o.get("frames").flatMap(x -> x.isNull() ? null : x.asArray()).orNull();
        frames.clear();
        if (todo1 != null) {
            for (NElement nElement : todo1) {
                frames.add(new NaruTaskFrameImpl(nElement));
            }
        }
        NArrayElement history1 = o.get("history").flatMap(x -> x.isNull() ? null : x.asArray()).orNull();
        history.clear();
        historyLoaded = true;
        lazyHistoryLoader = null;
        if (history1 != null) {
            for (NElement nElement : history1) {
                history.add(new NaruMessage(nElement));
            }
        }
        NObjectElement props1 = o.get("env").flatMap(x -> x.isNull() ? null : x.asObject()).orNull();
        env.clear();
        if (props1 != null) {
            for (NPairElement nElement : props1.namedPairs()) {
                env.put(nElement.key().asStringValue().orNull(),
                        NOptional.ofNullable(nElement.value())
                );
            }
        }
        NObjectElement inbox1 = o.get("inbox").flatMap(x -> x.isNull() ? null : x.asObject()).orNull();
        inbox.load(inbox1);
        NElement _doing = o.get("doing").orNull();
        this.doing = _doing == null ? null : NaruStatementHelper.of(_doing);
        // the actor is identity, so it is restored before anything can consult it
        NElement _actor = o.get("actor").orNull();
        this.currentActor = (_actor == null || _actor.isNull()) ? null : NaruActor.of(_actor);
        return this;
    }


    @Override
    public long id() {
        return id;
    }

    @Override
    public boolean isFg() {
        return id == session.foregroundTaskId();
    }

    @Override
    public NPath sessionDir() {
        return sessionDir;
    }

    @Override
    public NPath workingDir() {
        return workingDir;
    }

    public NaruTaskImpl _setTaskTags(Set<String> taskTags) {
        this.taskToolTags.clear();
        if (taskTags != null) {
            for (String t : taskTags) {
                // go through addToolTag so an unknown tag still throws here rather than
                // being stored and surfacing as a silent no-op later
                addToolTag(t);
            }
        }
        return this;
    }


    public NaruTaskImpl _setInputMode(NaruInputMode inputMode) {
        this.inputMode = inputMode;
        return this;
    }

    public NaruTaskImpl _setWorkingDir(NPath workingDir) {
        this.workingDir = workingDir;
        return this;
    }

    public NaruTaskImpl _setSessionDir(NPath sessionDir) {
        this.sessionDir = sessionDir;
        return this;
    }

    public NaruTaskImpl _setMode(NaruPromptMode mode) {
        this.promptMode = mode;
        return this;
    }


    public NaruTaskImpl _setInputBuffer(String inputBuffer) {
        this.inputBuffer = inputBuffer;
        return this;
    }

    public NaruTaskImpl _setLastResult(NaruMessage lastResult) {
        this.lastResult = lastResult;
        return this;
    }

    public NaruTaskImpl _setReturnResult(NElement returnResult) {
        this.returnResult = returnResult;
        return this;
    }

    public NaruTaskImpl _setModel(NaruModelConfig model) {
        this.model = model;
        return this;
    }

    public NaruTaskImpl _setModelHint(String modelHint) {
        this.modelHint = modelHint;
        this.resolvedModelHint = null;
        return this;
    }

    @Override
    public NaruTask setSessionDir(NPath sessionDir) {
        this.sessionDir = sessionDir;
        fireChanged();
        return this;
    }

    @Override
    public NaruInputMode inputMode() {
        return inputMode;
    }

    @Override
    public NaruTask inputMode(NaruInputMode inputMode) {
        if (inputMode != null) {
            if (inputMode != this.inputMode) {
                this.inputMode = inputMode;
                fireChanged();
            }
        }
        return this;
    }

    protected void fireChanged() {
        this.modificationDate = Instant.now();
        version++;
        ((NaruSessionImpl) session).fireChangedTask(id());
    }

    public NaruSession session() {
        return session;
    }

    @Override
    public NaruPromptMode promptMode() {
        if (promptMode != null) {
            return promptMode;
        }
        return session().registry().mode(NaruPromptMode.DEFAULT).get();
    }

    @Override
    public NaruTask promptMode(NaruPromptMode newMode) {
        if (newMode != null) {
            NaruPromptMode oldMode = promptMode();
            if (!newMode.equals(oldMode)) {
                this.promptMode = newMode;
                // Let session extensions react to a human mode switch. They are the only
                // ones that know what a mode means for them, and the core does not.
                for (NaruSessionExtension ext : session().registry().sessionExtensions()) {
                    try {
                        ext.onModeChanged(this, oldMode, newMode);
                    } catch (Exception e) {
                        // an extension must never be able to break a mode switch
                        addHistory(NaruMessage.engine(NMsg.ofC("session extension '%s' failed on mode change: %s",
                                ext.name(), e).asDebug().withIntent(NMsgIntent.FAIL)));
                    }
                }
            } else {
                this.promptMode = newMode;
            }
        }
        return this;
    }

    @Override
    public String getExtraContext() {
        return extraContext;
    }

    @Override
    public NaruTask setExtraContext(String extraContext) {
        this.extraContext = extraContext;
        fireChanged();
        return this;
    }

    @Override
    public void log(NaruLogMode mode, NMsg s) {
        if (mode == NaruLogMode.SCHEDULER) {
            if (isTrace()) {
                session().log(mode, s, id());
            }
        } else {
            // stamped with this task's id: a host that shows several tasks at once must not
            // have to guess which one produced a line (plan §0 check 2)
            session().log(mode, s, id());
        }
    }

    /**
     * The registered definitions for the tags this task holds.
     *
     * <p>The definitions are <b>derived</b> from the granted names on every call rather
     * than kept beside them in a second list. A parallel list is the kind of thing that
     * drifts: an add that updated one and not the other produced a task whose
     * {@code findTools()} gate (which reads names) and whose {@code findToolTags()}
     * listing (which read definitions) disagreed. Unknown names -- a tag whose provider
     * was removed after the task was loaded -- have no definition and are skipped here;
     * {@link #warnOnUnknownTaskToolTags()} already reported them.
     */
    public List<NaruToolTag> findToolTags() {
        List<NaruToolTag> out = new ArrayList<>();
        for (String name : taskToolTags) {
            NaruToolTag tag = session().registry().findAvailableTag(name).orNull();
            if (tag != null) {
                out.add(tag);
            }
        }
        return out;
    }

    @Override
    public Set<String> findToolTagNames() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(taskToolTags));
    }

    public NaruTask addToolTag(String toolTag) {
        NaruToolTag tag = session().registry().findAvailableTag(toolTag).get();
        if (taskToolTags.add(NNameFormat.LOWER_KEBAB_CASE.format(tag.name()))) {
            fireToolTagsChanged();
        }
        return this;
    }

    /**
     * Internal spawn seeding: adds a granted tag name without resolving it through the
     * registry, so a spawn can pass through a tag whose provider is not (or is no longer)
     * installed. This is the same contract the task loader uses: the name is kept — it
     * still round-trips and is not silently dropped — and an unknown tag warns.
     * Use {@link #addToolTag(String)} for tags that must exist.
     */
    public NaruTask _seedToolTagLenient(String toolTag) {
        String normalized = NNameFormat.LOWER_KEBAB_CASE.format(NStringUtils.strip(toolTag));
        if (!normalized.isEmpty()) {
            taskToolTags.add(normalized);
        }
        return this;
    }

    public NaruTask removeToolTag(String toolTag) {
        String normalized = NNameFormat.LOWER_KEBAB_CASE.format(NStringUtils.strip(toolTag));
        if (taskToolTags.remove(normalized)) {
            fireToolTagsChanged();
        }
        return this;
    }

    /**
     * Tells the session's listeners the permission floor moved. The grant is the only standing
     * decision a task can change without an event or a status transition, and a UI that mirrors
     * it — the composer's tag strip, the tags panel — goes stale within one model call without
     * this edge. A listener that throws must not undo the grant, so the dispatch is guarded.
     */
    private void fireToolTagsChanged() {
        NaruSession s = session;
        if (!(s instanceof NaruSessionImpl)) {
            return;
        }
        try {
            ((NaruSessionImpl) s).fireToolTagsChanged(this);
        } catch (RuntimeException ignored) {
            // the grant stands; a broken listener is the listener's problem
        }
    }

    /**
     * Reports every held tag name that no provider declares. Such a tag reveals no tool
     * (it cannot match an unregistered tool's tag set), so it is a permission the user
     * believes they hold and do not. The name is kept so it survives a round trip and is
     * not silently dropped; the warning is what keeps the gap visible.
     */
    private void warnOnUnknownTaskToolTags() {
        for (String name : taskToolTags) {
            if (session().registry().findAvailableTag(name).isEmpty()) {
                addHistory(NaruMessage.engine(NMsg.ofC(
                        "⚠ task %s holds tool tag '%s' but no provider declares it; the tag is kept and reveals no tool",
                        id(), name).asWarning().withIntent(NMsgIntent.FAIL)));
            }
        }
    }

    public NaruTask addToolExclusion(String toolName) {
        if (excludedTools.add(toolName)) {
            fireToolExclusionsChanged();
        }
        return this;
    }

    public NaruTask removeToolExclusion(String toolName) {
        if (excludedTools.remove(toolName)) {
            fireToolExclusionsChanged();
        }
        return this;
    }

    /**
     * Tells the session's listeners the exclusion set moved. Same contract as
     * {@link #fireToolTagsChanged()}: only a real change fires, and the dispatch cannot fail
     * the caller.
     */
    private void fireToolExclusionsChanged() {
        NaruSession s = session;
        if (!(s instanceof NaruSessionImpl)) {
            return;
        }
        try {
            ((NaruSessionImpl) s).fireToolExclusionsChanged(this);
        } catch (RuntimeException ignored) {
            // the exclusion stands; a broken listener is the listener's problem
        }
    }

    public Set<String> findToolExclusions() {
        return Collections.unmodifiableSet(excludedTools);
    }

    public List<NaruToolDefinition> findTools() {
        List<NaruToolDefinition> toolDefinitions = new ArrayList<>();
        NaruPromptMode mode = promptMode();
        NaruSessionImpl sessionImpl = session instanceof NaruSessionImpl ? (NaruSessionImpl) session : null;
        boolean effectAnd = sessionImpl != null && sessionImpl.isEffectTagAndEnabled();
        boolean effectAndWarn = sessionImpl != null && sessionImpl.isEffectTagAndWarn();
        List<String> wouldBeHidden = effectAndWarn ? new ArrayList<>() : null;
        for (NaruTool t : session().registry().tools().values()) {
            // Visibility is a check too: a tool the actor may not call is never offered
            // to the model, so the denial is invisible instead of a runtime error the
            // model would have to recover from.
            // DENY hides a tool; ASK keeps it visible so a call can create an approval ticket.
            net.thevpc.naru.api.access.NaruAccessDecision toolAccess =
                    NaruAccessGuard.check(this, NaruResource.tool(t.name(), t.tags()), NaruAction.CALL);
            if (!toolAccess.allowed() && !toolAccess.requiresApproval()) {
                continue;
            }
            if (!mode.acceptToolTags(t.tags())) {
                continue;
            }
            // isRelevant is the tool's own veto: the one gate a tool needs for a
            // decision only it can make (is there anything to remove, is the
            // feature behind it switched on). Honoured here so the single list
            // this returns -- the tools sent to the model, the "Available tools"
            // prompt line and /tools list all read it -- cannot disagree with
            // what a tool believes about itself.
            if (!t.isRelevant(this)) {
                continue;
            }
            Set<String> tt = t.tags();
            if (excludedTools.contains(t.name())) {
                continue;
            }
            if (tt.isEmpty()) {
                // fail-closed: a tool with no tag has nothing to match against, so it is
                // hidden unless it explicitly declares itself a core/essential tool.
                // "no tags" must never read as "no permission needed".
                if (t.isEssential()) {
                    toolDefinitions.add(t.getDefinition(this));
                }
            } else if (effectAnd) {
                if (matchesToolTagsAnd(tt)) {
                    toolDefinitions.add(t.getDefinition(this));
                }
            } else if (matchesToolTagsOr(tt)) {
                toolDefinitions.add(t.getDefinition(this));
                if (wouldBeHidden != null && !matchesToolTagsAnd(tt)) {
                    // warning mode (O3): visible under today's OR rule but withdrawn once
                    // every effect tag must be granted.
                    wouldBeHidden.add(t.name());
                }
            }
        }
        if (wouldBeHidden != null && !wouldBeHidden.isEmpty()) {
            sessionImpl.warnEffectTagAnd(wouldBeHidden);
        }
        // Sorted, not registered-order: tool definitions sit at position 0 of the
        // cached prefix on every wire that caches, so a reordering here invalidates
        // the entire conversation cache. Registry order depends on which toolsets
        // happened to load first, which is not something a restart preserves.
        toolDefinitions.sort(Comparator.comparing(NaruToolDefinition::getName));
        return toolDefinitions;
    }

    /**
     * Today's rule (and the default): a tool is visible when <em>any</em> of its tags is
     * granted.
     */
    private boolean matchesToolTagsOr(Set<String> tt) {
        for (String x : tt) {
            if (taskToolTags.contains(NNameFormat.LOWER_KEBAB_CASE.format(x))) {
                return true;
            }
        }
        return false;
    }

    /**
     * The O3 gate. The <em>effect</em> tags ({@code write}, {@code exec}, {@code network})
     * must all be granted, while the remaining <em>domain</em> tags keep the OR rule: a tool
     * is visible when every effect it declares is held and, if it also declares domain tags,
     * at least one of those is held.
     */
    private boolean matchesToolTagsAnd(Set<String> tt) {
        boolean anyEffect = false;
        boolean allEffectsGranted = true;
        boolean anyDomain = false;
        boolean anyDomainGranted = false;
        for (String x : tt) {
            String tag = NNameFormat.LOWER_KEBAB_CASE.format(x);
            boolean granted = taskToolTags.contains(tag);
            if (EFFECT_TAGS.contains(tag)) {
                anyEffect = true;
                if (!granted) {
                    allEffectsGranted = false;
                }
            } else {
                anyDomain = true;
                if (granted) {
                    anyDomainGranted = true;
                }
            }
        }
        if (!allEffectsGranted) {
            return false;
        }
        if (anyDomain) {
            return anyDomainGranted;
        }
        return anyEffect;
    }

    /**
     * The effect tags for the O3 AND rule: a tool that mutates state or reaches outside the
     * process must hold <em>all</em> of them, not any one.
     */
    private static final Set<String> EFFECT_TAGS = Set.of(
            NaruToolTags.WRITE, NaruToolTags.EXECUTE, NaruToolTags.NETWORK);

    @Override
    public NaruModelRequest context(NaruSource... sources) {
        List<NaruToolDefinition> toolDefinitions = findTools();
        List<MarkdownWithHeader> headerAndTexts = loadLoadModelAgentInfos(sources);
        Set<NaruSource> sourcesOk = new HashSet<>();
        if (sources != null) {
            for (NaruSource s : sources) {
                if (s != null) {
                    sourcesOk.add(s);
                }
            }
        }
        List<NaruMessage> all = new ArrayList<>();
        if (sourcesOk.contains(NaruSource.SYSTEM)) {
            all.addAll(systemHistory.stream().map(x ->
                            {
                                NaruMessage m = x.apply(NaruTaskImpl.this);
                                return m.copy().setSource(NaruSource.SYSTEM).setSourceName("system");
                            }
                    ).collect(Collectors.toList())
            );
        }
        String spmt = promptMode().systemPrompt();
        if (!NStringUtils.isBlank(spmt)) {
            all.add(NaruMessage.system(spmt).setSource(NaruSource.MODE).setSourceName(NNameFormat.LOWER_KEBAB_CASE.format(promptMode().name())));
        }
        // No outer SYSTEM gate here: an extension declares the sources it needs, and the
        // per-extension test below is the filter. Gating on SYSTEM would silently drop
        // every extension that contributes under a source of its own, which is exactly
        // what naru-skills does.
        for (NaruSessionExtension extension : session().registry().sessionExtensions()) {
            if (Collections.disjoint(extension.sources(), sourcesOk) || !extension.isRelevant(this)) {
                continue;
            }
            for (NaruMessage m : extension.contribute(this)) {
                NaruMessage c = m.copy().setSource(extension.source());
                // the extension name is the default attribution, but an extension that
                // knows more than that (a file path, a plan id) may say so itself
                if (NBlankable.isBlank(c.getSourceName())) {
                    c.setSourceName(extension.name());
                }
                all.add(c);
            }
        }
        HashMap<String, NElement> env = new HashMap<>();
        for (MarkdownWithHeader h : headerAndTexts) {
            if (!h.header().isEmpty()) {
                ((NaruSessionImpl) session)._reportUsing(h.source());
                env.putAll(h.header());
            }
            if (!NBlankable.isBlank(h.body())) {
                ((NaruSessionImpl) session)._reportUsing(h.source());
                switch (h.sourceType()) {
                    case CLASSPATH: {
                        all.add(
                                NaruMessage.system(
                                        "### AGENT CLASSPATH:\n" + h.body()
                                ).setSource(NaruSource.CLASSPATH).setSourceName(h.source().toString())
                        );
                        break;
                    }
                    case USER_HOME: {
                        all.add(
                                NaruMessage.system(
                                        "### USER CONTEXT:\n" + h.body()
                                ).setSource(NaruSource.USER_HOME).setSourceName(h.source().toString())
                        );
                        break;
                    }
                    case WORKSPACE: {
                        all.add(
                                NaruMessage.system(
                                        "### USER WORKSPACE CONTEXT:\n" + h.body()
                                ).setSource(NaruSource.USER_HOME).setSourceName(h.source().toString())
                        );
                        break;
                    }
                    case PROJECT: {
                        all.add(
                                NaruMessage.system(
                                        "### PROJECT CONTEXT:\n" + h.body()
                                ).setSource(NaruSource.PROJECT).setSourceName(h.source().toString())
                        );
                        break;
                    }
                    case FOLDER: {
                        all.add(
                                NaruMessage.system(
                                        "### PROJECT FOLDER CONTEXT: " + h.source().relativize(sessionDir) + "\n" + h.body()
                                ).setSource(NaruSource.PROJECT).setSourceName(h.source().toString())
                        );
                        break;
                    }
                }
            }
        }

//        String[] agentFileNames = resolveAgentFileNames();
//        if (sourcesOk.contains(NaruSource.CLASSPATH)) {
//            all.addAll(loadAgentClassPath(agentFileNames));
//        }
        Predicate<String> namePredicate = x -> x.endsWith(".md");
        Predicate<NPath> pathPredicate = x -> x.name().endsWith(".md");
        Comparator<NPath> pathComparator = Comparator.comparing(x -> x.name());
        if (sourcesOk.contains(NaruSource.USER_HOME)) {
            for (NPath p : NPath.ofUserHome().resolve(".naru/agent/").list().stream().filter(pathPredicate)
                    .sorted(pathComparator)
                    .collect(Collectors.toList())) {
                MarkdownWithHeader h = MarkdownWithHeader.of(p, NaruSource.USER_HOME).orNull();
                if (h != null) {
                    ((NaruSessionImpl) session)._reportUsing(h.source());
                    env.putAll(h.header());
                    if (!h.body().isEmpty()) {
                        all.add(
                                NaruMessage.user(
                                        "### USER LOCAL SPECIFIC CONTEXT: " + h.source().relativize(sessionDir) + "\n" + h.body()
                                ).setSource(NaruSource.PROJECT).setSourceName(h.source().toString())
                        );
                    }
                }
            }
        }
        // add project/folder level agent files
        if (sourcesOk.contains(NaruSource.PROJECT) || sourcesOk.contains(NaruSource.FOLDER)) {
            if (!workingDir.startsWith(sessionDir)) {
                if (sourcesOk.contains(NaruSource.PROJECT)) {
                    for (NPath p : ((NaruSessionImpl) session).listOverridablePaths(
                            sessionDir.resolve(".naru/agent"),
                            sessionDir.resolve(".naru/local/agent"),
                            namePredicate
                    )) {
                        MarkdownWithHeader h = MarkdownWithHeader.of(p, NaruSource.USER_HOME).orNull();
                        if (h != null) {
                            ((NaruSessionImpl) session)._reportUsing(h.source());
                            env.putAll(h.header());
                            if (!h.body().isEmpty()) {
                                all.add(
                                        NaruMessage.user(
                                                "### USER PROJECT SPECIFIC CONTEXT: " + h.source().relativize(sessionDir) + "\n" + h.body()
                                        ).setSource(NaruSource.PROJECT).setSourceName(h.source().toString())
                                );
                            }
                        }
                    }
                }
            } else {
                List<NPath> dirs = new ArrayList<>();
                NPath p = workingDir;
                while ((p != null && (p.equals(sessionDir) || p.startsWith(sessionDir)))) {
                    dirs.add(p);
                    if (p.equals(sessionDir)) break;
                    p = p.parent();
                }
                // reverse: sessionDir first, workingDir last (specific wins)
                Collections.reverse(dirs);
                for (NPath dir : dirs) {
                    NaruSource st = dir.equals(sessionDir) ? NaruSource.PROJECT : NaruSource.FOLDER;

                    for (NPath pp : ((NaruSessionImpl) session).listOverridablePaths(
                            dir.resolve(".naru/agent"),
                            dir.resolve(".naru/local/agent"),
                            namePredicate
                    )) {
                        MarkdownWithHeader h = MarkdownWithHeader.of(pp, NaruSource.USER_HOME).orNull();
                        if (h != null) {
                            ((NaruSessionImpl) session)._reportUsing(h.source());
                            env.putAll(h.header());
                            if (!h.body().isEmpty()) {
                                all.add(
                                        NaruMessage.user(
                                                st == NaruSource.PROJECT ?
                                                        ("### USER PROJECT SPECIFIC CONTEXT: \n" + h.body())
                                                        : ("### USER FOLDER SPECIFIC CONTEXT: " + h.source().relativize(sessionDir) + "\n" + h.body())
                                        ).setSource(st).setSourceName(h.source().toString())
                                );
                            }
                        }
                    }
                }
            }
        }

        // OpenCode-compatible AGENTS.md discovery (with CLAUDE.md fallback per directory).
        // This is additive to NARU's .naru/agent files above and honours the same source gates.
        String xdgConfigHome = System.getenv("XDG_CONFIG_HOME");
        NPath configHome = NBlankable.isBlank(xdgConfigHome) ? null : NPath.of(xdgConfigHome);
        for (AgentsInstructions.Instruction instruction : AgentsInstructions.discover(
                NPath.ofUserHome(), configHome, sessionDir, workingDir)) {
            if (instruction.scope() == AgentsInstructions.Scope.GLOBAL) {
                if (!sourcesOk.contains(NaruSource.USER_HOME)) {
                    continue;
                }
            } else if (!sourcesOk.contains(NaruSource.PROJECT)
                    && !sourcesOk.contains(NaruSource.FOLDER)) {
                continue;
            }
            try {
                NPath file = instruction.file();
                ((NaruSessionImpl) session)._reportUsing(file);
                String body = file.readString();
                if (NBlankable.isBlank(body)) {
                    continue;
                }
                String label = switch (instruction.scope()) {
                    case GLOBAL -> "GLOBAL";
                    case PROJECT -> "PROJECT";
                    case FOLDER -> "FOLDER";
                };
                String heading = "### " + label + " INSTRUCTIONS (" + file.name()
                        + "): " + file;
                all.add(NaruMessage.system(heading + "\n" + body.trim())
                        .setSource(instruction.source())
                        .setSourceName(file.toString()));
            } catch (RuntimeException ignored) {
                // an unreadable instruction file must not break request construction
            }
        }

        if (sourcesOk.contains(NaruSource.PROJECT) || sourcesOk.contains(NaruSource.FOLDER)
                || sourcesOk.contains(NaruSource.SYSTEM)) {
            String refs = ExternalReferences.render(ExternalReferences.discover(this));
            if (!NBlankable.isBlank(refs)) {
                all.add(NaruMessage.system(refs).setSource(NaruSource.PROJECT).setSourceName("references"));
            }
        }

        if (sourcesOk.contains(NaruSource.USER)) {
            // wireContextView, not renderedContextView: this is the list that becomes a
            // provider request, so a summary has to leave here as a role a provider knows.
            all.addAll(NaruContextViews.wireContextView(history).stream()
                    .map(x -> x.copy().setSource(NaruSource.USER))
                    .collect(Collectors.toList()));
        }
        return new NaruModelRequest(
                all,
                toolDefinitions,
                env
        ).withCacheableContext(NaruContextSegmenter.segment(all, toolDefinitions));
    }

    @Override
    public boolean removeHistoryAt(int index) {
        ensureHistoryLoaded();
        if (index >= 0 && index < history.size()) {
            history.remove(index);
            fireChanged();
            return true;
        }
        return false;
    }

    @Override
    public int pc() {
        if (frames.isEmpty()) {
            return -1;
        }
        return frames.peek().pc();
    }

    @Override
    public NaruTask pc(int nextPc) {
        if (!frames.isEmpty()) {
            frames.peek().pc(nextPc);
            fireChanged();
        }
        return this;
    }

    @Override
    public int clearHistory() {
        ensureHistoryLoaded();
        int count = history.size();
        history.clear();
        if (count > 0) {
            fireChanged();
        }
        return count;
    }

    @Override
    public List<NaruMessage> history() {
        ensureHistoryLoaded();
        return Collections.unmodifiableList(new ArrayList<>(history));
    }

    @Override
    public net.thevpc.naru.api.store.NaruMessageStore messages() {
        if (session instanceof NaruSessionImpl) {
            return ((NaruSessionImpl) session).taskMessages(id);
        }
        throw new UnsupportedOperationException("durable message store is unavailable for this session");
    }

    @Override
    public List<NaruMessage> contextView() {
        ensureHistoryLoaded();
        return Collections.unmodifiableList(NaruContextViews.renderedContextView(history));
    }

    @Override
    public void setHistory(List<NaruMessage> messages) {
        ensureHistoryLoaded();
        history.clear();
        if (messages != null) {
            history.addAll(messages);
        }
        // One fireChanged for the whole replacement. Doing this item by item would persist
        // a partial compaction after every step, and a crash in between would leave a
        // summary item with no exclusions -- the context view quietly missing everything the
        // summary claims to stand for, with nothing in the session recording why.
        fireChanged();
    }

    @Override
    public NaruMessage insertHistory(int index, NaruMessage message) {
        ensureHistoryLoaded();
        ensureHistoryLoaded();
        int at = Math.max(0, Math.min(index, history.size()));
        history.add(at, message);
        fireChanged();
        return message;
    }

    @Override
    public NaruModelConfig model() {
        if (model != null) {
            return model;
        }
        if (modelHint != null) {
            // the spawn-time hint (spec.model() or the policy model), resolved the
            // first time it is actually needed
            if (resolvedModelHint != null) {
                return resolvedModelHint;
            }
            NOptional<NaruModelConfig> hinted = session().findModel(modelHint);
            if (hinted.isPresent()) {
                resolvedModelHint = hinted.get();
                return resolvedModelHint;
            }
        }
        NaruTask parent = parent().orNull();
        if (parent != null) {
            // a child inherits the parent's model by default, and follows the parent's
            // resolution lazily instead of snapshotting it at spawn
            NaruModelConfig inherited = parent.model();
            if (inherited != null) {
                return inherited;
            }
        }
        return fallbackModel();
    }

    /**
     * Resolve only a model the user or caller explicitly selected. A catalog entry
     * being available is not a selection: silently choosing one can send prompts to
     * an unintended provider or incur an unexpected cost.
     */
    private NaruModelConfig fallbackModel() {
        if (!modelResolutionAttempted) {
            modelResolutionAttempted = true;
            resolvedConfiguredModel = resolveConfiguredModel();
        }
        return resolvedConfiguredModel;
    }

    private NaruModelConfig resolveConfiguredModel() {
        NaruSession session = session();
        NaruModelConfig requestedModel = null;
        if (session instanceof NaruSessionImpl) {
            requestedModel = ((NaruSessionImpl) session).sessionModel();
        }
        if (requestedModel == null) {
            requestedModel = session.getProjectEnv("model")
                    .map(NaruModelConfig::new)
                    .orNull();
        }
        if (requestedModel == null) {
            return null;
        }

        NaruModelConfig model = null;
        if (!NBlankable.isBlank(requestedModel.name())) {
            model = session.findModel(requestedModel.name()).orNull();
        }
        if (model == null && !NBlankable.isBlank(requestedModel.model())) {
            String requestedKey = NBlankable.isBlank(requestedModel.provider())
                    ? requestedModel.model()
                    : requestedModel.key().toString();
            model = session.findModel(requestedKey).orNull();
        }
        if (model == null) {
            addHistory(NaruMessage.engine(NMsg.ofC("Selected model %s was not found. Choose an available model with /model list, then select it with /model use <key>.", requestedModel).asError().withIntent(NMsgIntent.FAIL)));
        }
        return model;
    }

    @Override
    public NaruTask model(NaruModelConfig model) {
        NaruModelConfig old = this.model;
        this.model = model;
        fireChanged();
        // A model switch re-resolves the existing setting against the new
        // capability. The event is published without a resolution because the
        // capability lookup can be network-bound; the first call (or /thinking)
        // reports any warning once the real capability is known.
        boolean changed = old == null ? model != null : !old.equals(model);
        if (changed) {
            net.thevpc.naru.api.model.NaruThinkingSupport.publishModelChanged(this);
        }
        return this;
    }

    @Override
    public int trimHistory(int count) {
        ensureHistoryLoaded();
        if (count > 0) {
            if (count >= history.size()) {
                int i = clearHistory();
                fireChanged();
                return i;
            } else {
                history.subList(0, history.size() - count).clear();
                fireChanged();
                return count;
            }
        }
        return 0;
    }


    @Override
    public boolean hasMoreStatements() {
        if (!frames.isEmpty()) {
            normalizeRunContext();
            return !frames.isEmpty();
        } else {
            return false;
        }
    }


    private void normalizeRunContext() {
        while (!frames.isEmpty()) {
            List<NaruStatement> a = frames.peek().todo;
            if (a.isEmpty()) {
                popFrame();
            } else {
                return;
            }
        }
        fireChanged();
        ((NaruSessionImpl) session).checkpointMessage(id());
    }

    @Override
    public NaruTask addStatement(NaruStatement any) {
        if (frames.isEmpty()) {
            frames.add(new NaruTaskFrameImpl());
        }
        if (frames.peek().todo.isEmpty()) {
            frames.peek().todo.add(any);
        } else {
            frames.peek().todo.add(any);
        }
        fireChanged();
        return this;
    }

    @Override
    public NaruTask prependStatement(NaruStatement any) {
        if (frames.isEmpty()) {
            frames.add(new NaruTaskFrameImpl());
        }
        if (frames.peek().todo.isEmpty()) {
            frames.peek().todo.add(any);
        } else {
            frames.peek().todo.add(0, any);
        }
        fireChanged();
        return this;
    }

    @Override
    public NaruTask prependStatements(NaruStatement... any) {
        if (frames.isEmpty()) {
            frames.add(new NaruTaskFrameImpl());
        }
        if (frames.peek().todo.isEmpty()) {
            frames.peek().todo.addAll(Arrays.asList(any));
        } else {
            frames.peek().todo.addAll(0, Arrays.asList(any));
        }
        fireChanged();
        return this;
    }

    @Override
    public NaruTask loadFiles(NPath... any) {
        for (NPath path : any) {
            if (path != null) {
                if (path.exists() && path.isFile()) {
                    addStatements(parseFile(path).get().toArray(new NaruStatement[0]));
                } else {
                    addHistory(NaruMessage.engine(NMsg.ofC("Skipping file %s: does not exist", path).asDebug().withIntent(NMsgIntent.SETTINGS)));
                }
            }
        }
        return this;
    }

    @Override
    public NaruTask loadLines(String... any) {
        List<NaruStatement> all = new ArrayList<>();
        for (String path : any) {
            if (path != null) {
                NaruStatement p = parseStatement(path).orNull();
                if (p != null) {
                    all.add(p);
                }
            }
        }
        addStatements(all.toArray(new NaruStatement[0]));
        return this;

    }

    @Override
    public NaruTask addStatements(NaruStatement... any) {
        if (any != null) {
            for (NaruStatement s : any) {
                if (s != null) {
                    addStatement(s);
                }
            }
        }
        return this;
    }

    @Override
    public void throwError(NMsg nMsg) {
        addHistory(NaruMessage.engine(NMsg.ofC("Error : %s", nMsg).withLevel(
                nMsg.level()==null? Level.SEVERE :nMsg.level()
        ).withIntent(
                nMsg.intent()==null? NMsgIntent.FAIL :nMsg.intent()
        )));
    }

    @Override
    public String inputBuffer() {
        return inputBuffer;
    }

    @Override
    public NaruTask inputBuffer(String buffer) {
        String n = buffer == null ? "" : buffer;
        if (!Objects.equals(n, this.inputBuffer)) {
            this.inputBuffer = n;
            fireChanged();
        }
        return this;
    }

    @Override
    public boolean addHistory(String m) {
        if (!NBlankable.isBlank(m)) {
            // This is the typed-input path, which is the only place a new user
            // turn genuinely begins. Marking it here rather than in
            // addHistory(NaruMessage) keeps agent-generated user-role messages
            // — statement results, tool output — from being mistaken for the
            // start of a turn, which would fragment the conversation into
            // segments too small to be worth caching.
            addHistory(NaruMessage.user(m).setTurnBoundary(true));
            return true;
        }
        return false;
    }

    @Override
    public void addSystemHistory(Function<NaruTask, NaruMessage> sysHistory) {
        if (sysHistory != null) {
            systemHistory.add(sysHistory);
        }
    }

    @Override
    public void addHistory(NaruMessage assistantMsg) {
        if (assistantMsg == null) {
            return;
        }
        ensureHistoryLoaded();
        boolean userTurn = false;
        if (assistantMsg.getRole().equals(NaruRole.system)) {
            systemHistory.add(s -> assistantMsg);
        } else {
            if (assistantMsg.getRole().equals(NaruRole.user)) {
                userQueriesCount++;
                userTurn = true;
            }
            history.add(assistantMsg);
            publishToInteraction(assistantMsg);
        }
        fireChanged();
        ((NaruSessionImpl) session).checkpointMessage(id());
    }

    /**
     * Draw a message for a host that watches the session rather than the store.
     *
     * <p>History is the durable record, but a {@link NaruInteraction} host -- the terminal,
     * the command line, an embedder -- only ever sees what it is written to, and it does not
     * tail the stored messages the way the desktop does. Every turn notice and every
     * non-streamed answer became a history message when the statements stopped calling
     * {@code log} by hand, which left such a host with an empty transcript for the whole
     * turn: the session looks like it ignored what the user typed. Publishing at the append
     * site means a statement cannot forget to report its own output again.
     *
     * <p>Severity picks the channel, because the messages already declare it: a warning or
     * error is agent output the user must see, an informational or {@code fine} line is
     * progress, and anything below {@code FINE} is engine chatter that belongs in history
     * only -- it was never printed before either, and printing it would bury the answer.
     *
     * <p>Written before persistence on purpose: the desktop reads the same message back from a
     * checkpoint callback and settles it onto the line already on screen instead of drawing it
     * twice, so writing first turns that match from a race into a certainty.
     */
    private void publishToInteraction(NaruMessage message) {
        NMsg content = message.getContent();
        if (content == null || content.isBlank()) {
            return;
        }
        NaruRole role = message.getRole();
        if (role == NaruRole.assistant) {
            // chat() drew the channels live, token by token, whenever the model streamed them.
            // What it did not draw is expanded here by the same rule that classifies a reloaded
            // session: a batch response then puts its reasoning on the reasoning channel instead
            // of losing it, and the terminal cannot disagree with the desktop about which channel
            // a turn's text belongs to.
            for (NaruReplayItem item : NaruTranscriptReplay.replay(id(), List.of(message))) {
                NaruLogMode mode = item.mode();
                if (mode == NaruLogMode.MODEL_THINKING && !reasoningStreamed) {
                    log(mode, item.text());
                } else if (mode == NaruLogMode.MODEL_RESPONSE && !responseStreamed) {
                    log(mode, item.text());
                }
            }
        } else if (role == NaruRole.engine) {
            // one rule, shared with the restored transcript: the intent says reasoning, the level
            // says whether the reader has to act on it. A second copy of that decision written here
            // is how a line can come out of the desktop as narration and out of a reload as prose.
            NaruLogMode mode = NaruTranscriptReplay.modeOf(message);
            if (mode == NaruLogMode.PROGRESS
                    && content.normalizedLevel().intValue() < java.util.logging.Level.FINE.intValue()) {
                // the live stream keeps its own floor: modeOf has to classify every stored line,
                // including the FINEST chatter a log view can show, while printing it here would
                // bury the answer the way it always was
                return;
            }
            log(mode, content);
        }
    }

    @Override
    public void setLastResult(NaruMessage lastResult) {
        this.lastResult = lastResult;
        fireChanged();
    }

    @Override
    public void setReturnResult(NElement returnResult) {
        this.returnResult = returnResult;
        fireChanged();
    }

    @Override
    public NElement getReturnResult() {
        return returnResult;
    }

    @Override
    public NaruMessage getLastResult() {
        return lastResult;
    }

    @Override
    public void tick() {
        if (doing != null) {
            //after crash, redo pending command
            try {
                doing.exec(this);
            } finally {
                doing = null;
                fireChanged();
            }
            return;
        }
        if (pendingStatement != null) {
            // if still waiting for complex mutiline command (like /for and /while) to complete
            if (frames.isEmpty()) {
                //log(NaruLogMode.SCHEDULER, NMsg.ofC("PENDING %s", pendingStatement.toElement()));
                //throwError(NMsg.ofC("PENDING %s", pendingStatement.toElement()));
                return;
            }
            NaruTaskFrameImpl frame = frames.get(frames.size() - 1);
            if (!frame.todo.isEmpty()) {
                if (pendingStatement.acceptStatement(frame.todo.get(0), this)) {
                    frame.todo.remove(0);
                    if (!pendingStatement.isPending()) {
                        NaruIncrementalStmt op2 = pendingStatement;
                        pendingStatement = null;
                        _exeRollableStmt(op2);
                        return;
                    } else {
                        //still pending
                        return;
                    }
                } else {
                    addHistory(NaruMessage.engine(NMsg.ofC("[%s] pending %s", id(), pendingStatement.toElement()).asDebug().withIntent(NMsgIntent.FAIL)));
                    throwError(NMsg.ofC("PENDING %s", pendingStatement.toElement()));
                    return;
                }
            }

            // 2. check live routine via PC
            String routineName = frame.runningRoutine();
            if (routineName == null) {
                //still pending
                return;
            }

            NaruRoutine routine = session()
                    .routine(routineName, this, false).orNull();
            if (routine == null) {
                //still pending
                return;
            }
            String line = routine.lineCommandAt(frame.pc());
            if (line == null) {
                addHistory(NaruMessage.engine(NMsg.ofC("PENDING %s", pendingStatement.toElement()).asDebug().withIntent(NMsgIntent.FAIL)));
                throwError(NMsg.ofC("PENDING %s", pendingStatement.toElement()));
                return;
            }
            NaruStatement n = parseStatement(line).orNull();
            if (n != null) {
                if (pendingStatement.acceptStatement(n, this)) {
                    frame.pc(routine.nextPc(frame.pc()));
                    if (!pendingStatement.isPending()) {
                        NaruIncrementalStmt op2 = pendingStatement;
                        pendingStatement = null;
                        _exeRollableStmt(op2);
                        return;
                    } else {
                        //still pending
                        return;
                    }
                } else {
                    addHistory(NaruMessage.engine(NMsg.ofC("[%s] pending %s", id(), pendingStatement.toElement()).asDebug().withIntent(NMsgIntent.FAIL)));
                    throwError(NMsg.ofC("PENDING %s", pendingStatement.toElement()));
                    return;
                }
            } else {
                //still pending
                return;
            }
        }
        if (taskMode() == NaruTaskMode.INTERACTIVE) {
            // if interactive mode and no stmts to run, inject readline
            if (!frames.isEmpty()) {
                if (frames.peek().todo.isEmpty() && NBlankable.isBlank(frames.peek().runningRoutine())) {
                    new NaruReadlineStmt().injected(true).creatorActor(session.userActor()).exec(this);
                    return;
                }
            } else {
                new NaruReadlineStmt().injected(true).creatorActor(session.userActor()).exec(this);
                return;
            }
        }
        // default run next statement or terminate
        NaruStatement op = this.nextStatement().orNull();
        if (op == null) {
            if (taskMode() == NaruTaskMode.INTERACTIVE) {
                new NaruReadlineStmt().injected(true).creatorActor(session.userActor()).exec(this);
            } else {
                status(NaruTaskStatus.DONE);
            }
        } else {
            if (op instanceof NaruIncrementalStmt incrementalStmt && incrementalStmt.isPending()) {
                this.pendingStatement = incrementalStmt;
                fireChanged();
                defaultAdvance(op);
                return;
            }
            _exeRollableStmt(op);
        }
    }

    private void _exeRollableStmt(NaruStatement op) {
        addHistory(NaruMessage.engine(NMsg.ofC("[%s] invoke : %s", id(), op.toElement()).asFiner().withIntent(NMsgIntent.PROGRESS)));
        doing = op;
        // A statement that names its author runs as that author: a tool call an agent
        // emitted is checked as the agent, and the identity is restored the moment the
        // statement ends, so a later statement of a different author is not tainted by it.
        NaruActor prevActor = currentActor;
        if (op.creatorActor() != null) {
            currentActor = op.creatorActor();
        }
        fireChanged();
        try {
            op.exec(this);
        } finally {
            doing = null;
            currentActor = prevActor;
            fireChanged();
        }
    }

    public boolean isTrace() {
        return getTaskEnv("trace", true).map(x -> NLiteral.of(x).asBoolean().orNull()).orElse(false);
    }

    @Override
    public void invokeDirective(String line) {
        if (line.startsWith("/")) {
            line = line.substring(1).trim();
        } else {
            addHistory(NaruMessage.directive(NMsg.ofC("Unknown directive : %s", line).asError()));
            return;
        }
        int idx = line.indexOf(' ');
        String cmd = line;
        if (idx != -1) {
            cmd = line.substring(0, idx);
            line = line.substring(idx + 1).trim();
        } else {
            line = "";
        }
        NaruDirective dir = session().registry().findDirective(cmd).orNull();
        if (dir == null) {
            addHistory(NaruMessage.directive(NMsg.ofC("ERROR: Unknown directive '/" + cmd + "'. Available tools: " + session().registry().directives().keySet()).asError()));
            return;
        }
        invokeDirective(dir, new NaruDirectiveCallContextImpl(cmd, line, this));
    }

    public NaruStmtResult invokeDirective(NaruDirective dir, NaruDirectiveCallContext context) {
        // Central directive gate, symmetric with the tool gate in the registry: a
        // directive is a capability too, so it is checked before it runs. Denial is a
        // failed statement rather than an exception, so scripts can branch on it.
        NaruResource resource = NaruResource.directive(dir.name());
        NaruAccessDecision access = NaruAccessGuard.check(this, resource, NaruAction.CALL);
        if (!access.allowed()) {
            String msg;
            if (access.requiresApproval()
                    && NaruAccessGuard.consumeApproval(this, resource, NaruAction.CALL)) {
                msg = null;
            } else if (access.requiresApproval()) {
                net.thevpc.naru.api.access.NaruApprovalTicket ticket =
                        NaruAccessGuard.requestApproval(this, resource, NaruAction.CALL, access);
                msg = NaruAccessGuard.approvalMessage(this, resource, NaruAction.CALL, access, ticket);
            } else {
                msg = NaruAccessGuard.denyMessage(this, resource, NaruAction.CALL, access);
            }
            if (msg != null) {
                NMsg error = NMsg.ofC(msg).asError();
                addHistory(NaruMessage.directive(error));
                return NaruStmtResult.ofError(error);
            }
        }
        NaruStmtResult r;
        try {
            r = dir.execute(context);
        } catch (NCancelException e) {
            throw e;
        } catch (Exception e) {
            NMsg msg = NMsg.ofC("ERROR executing directive '/" + dir.name() + "': " + e.getMessage()).asError();
//            log(NaruLogMode.TRACE, msg);
            r = NaruStmtResult.ofError(msg, 127);
            addHistory(NaruMessage.directive(msg));
        }
        setTaskEnv("lastExitCode", NElement.of(r.exitCode()));
        setTaskEnv("lastResult", r.successValue());
        setTaskEnv("lastError", r.errorValue());
        return r;
    }

    private NOptional<NaruStatement> parseAsDirectiveStatement(String line) {
        if (line.startsWith("/")) {
            String line2 = line;
            if (line2.startsWith("/")) {
                line2 = line2.substring(1).trim();
            } else {
                return NOptional.ofNamedEmpty(NMsg.ofC("directive : %s", line2));
            }
            int idx = line2.indexOf(' ');
            String cmd = line2;
            if (idx != -1) {
                cmd = line2.substring(0, idx);
                line2 = line2.substring(idx + 1).trim();
            } else {
                line2 = "";
            }
            NOptional<NaruStatement> s = NaruStatementHelper.of(cmd, line2);
            if (s.isPresent()) {
                return s;
            }
            NaruDirective d = session().registry().findDirective(cmd).orNull();
            if (d == null) {
                return NOptional.ofNamedEmpty(NMsg.ofC("directive : %s", cmd));
            }
            if (d instanceof NaruStructuralDirective) {
                return NOptional.of(((NaruStructuralDirective) d).toStatement(line2, this));
            } else {
                return NOptional.of(new NaruDirectiveAsStmt(line));
            }
        }
        return NOptional.ofNamedEmpty(NMsg.ofC("directive : %s", line));
    }

    @Override
    public void invokeRoutine(String routineName) {
        NaruRoutine routine = session().routine(routineName, this, false).orNull();
        if (routine.isEmpty()) {
            addHistory(NaruMessage.engine(NMsg.ofC("Routine '%s' is empty. Nothing to execute.", NMsg.ofStyledPrimary1(routineName))
                    .asInfo().withIntent(NMsgIntent.FAIL)
            ));
            return;
        }
        String sysPrompt = "You are executing a script named '" + routineName + "'.\n" +
                "Here is the full script for context:\n" +
                routine.getFormattedText() + "\n" +
                "I will instruct you to execute one line at a time.";
        this.addHistory(NaruMessage.system(sysPrompt));
        this.pushFrame(routineName, false);
        this.tick();
    }

    private NaruStatement statementAtFrame(NaruTaskFrameImpl frame, boolean consume) {
        if (frame == null) {
            return null;
        }
        if (!frame.todo.isEmpty()) {
            NaruStatement r = frame.todo.get(0);
            if (consume) {
                frame.todo.remove(0);
                fireChanged();
            }
            return r;
        }

        String routineName = frame.runningRoutine();
        if (routineName == null) {
            return null; // anonymous frame, exhausted
        }
        NaruRoutine routine = session()
                .routine(routineName, this, false).orNull();
        if (routine == null) {
            return null;
        }
        String line = routine.lineCommandAt(frame.pc());
        if (line == null) {
            return null;
        }
        return parseStatement(line).orElse(new NaruNopStmt());
    }

    @Override
    public NOptional<NaruStatement> nextStatement() {
        while (!frames.isEmpty()) {
            NaruStatement z = statementAtFrame(frames.peek(), true);
            if (z != null) {
                return NOptional.of(z);
            }
            popFrame();
        }
        return NOptional.ofNamedEmpty("stmt");
    }

    @Override
    public NOptional<NaruStatement> peekStatement() {
        for (int i = frames.size() - 1; i >= 0; i--) {
            NaruStatement z = statementAtFrame(frames.get(i), false);
            if (z != null) {
                return NOptional.of(z);
            }
        }
        return NOptional.ofNamedEmpty("stmt");
    }

    @Override
    public NaruTaskFrame peekFrame() {
        if (frames.isEmpty()) {
            return null;
        }
        return frames.peek();
    }

    // Pop context (remove index 0)
    @Override
    public NaruTask popFrame() {
        if (!frames.isEmpty()) {
            NaruTaskFrame f2 = frame();
            NaruStmtResult lr = f2.getLastResult();
            frames.pop();
            if (!frames.isEmpty()) {
                NaruTaskFrameImpl p = frames.peek();
                if (p != null) {
                    p.lastResult(lr);
                }
            }
            normalizeRunContext();
            fireChanged();
        }
        return this;
    }

    @Override
    public NaruTaskFrame pushFrame(String routine, boolean inheritVars) {
        NaruTaskFrameImpl cc = new NaruTaskFrameImpl();
        if (NBlankable.isBlank(routine)) {
            cc.pc(-1);
            cc.inheritVars(inheritVars);
            frames.push(cc);
            fireChanged();
            return cc;
        } else {
            NaruRoutine r = session().routine(routine, this, false).orNull();
            if (r == null) {
                throwError(NMsg.ofC("Routine '%s' not found", routine));
                return null;
            }
            Integer pc = r.getLinesSet().firstKey();
            if (pc != null) {
                cc.pc(pc);
                cc.runningRoutine(routine);
                cc.inheritVars(inheritVars);
                frames.push(cc);
                fireChanged();
                return cc;
            } else {
                return null;
            }
        }
    }

    // Get the top RunContext (index 0) safely
    @Override
    public NaruTaskFrame frame() {
        return frames.isEmpty() ? null : frames.peek();
    }


    @Override
    public int[] pctrace() {
        List<Integer> list = new ArrayList<>();
        for (NaruTaskFrame ctx : frames) {
            list.add(ctx.pc());
        }
        return list.stream().mapToInt(x -> x).toArray();
    }

    /**
     * Prepends the init hooks found under {@code hookBase} to this task.
     *
     * @param forceWorkspace when true the shared workspace init
     *                       ({@code <shared:naru>/init.naru}) is included regardless of the
     *                       hook base; when false it is included only when {@code hookBase}
     *                       is the project root, which is the historical task-spawn rule
     * @param hookBase       directory whose {@code .naru/hooks} and {@code .naru/local/hooks}
     *                       are searched for {@code init.naru}; the task's working directory
     *                       at task-spawn, the new project root on {@code /sessiondir}
     */
    public void _prependInitHooks(boolean forceWorkspace, NPath hookBase) {
        List<NaruStatement> all = new ArrayList<>();
        if (forceWorkspace || (hookBase != null && hookBase.equals(sessionDir))) {
            NPath p = NPath.of(NStoreKey.ofShared(NId.of("net.thevpc.naru:naru"))).resolve("init.naru");
            if (p.exists() && p.isFile()) {
                List<NaruStatement> c = parseFile(p).orNull();
                if (c != null) {
                    all.addAll(c);
                }
            }
        }
        if (hookBase != null) {
            for (NPath path : ((NaruSessionImpl) session).listOverridablePaths(
                    hookBase.resolve(".naru/hooks"),
                    hookBase.resolve(".naru/local/hooks"),
                    a -> a.equals("init.naru")
            )) {
                List<NaruStatement> c = parseFile(path).orNull();
                if (c != null) {
                    all.addAll(c);
                }
            }
        }
        if (!all.isEmpty()) {
            prependStatements(all.toArray(new NaruStatement[0]));
        }
    }

    /**
     * Explicit hook entry point (WP7). {@code /sessiondir} calls this once with
     * {@link NaruEvent#SESSION_DIR_CHANGE}, which forces the shared workspace init and reads the
     * hooks from the new project root. Task creation calls it with
     * {@link NaruEvent#TASK_SPAWNED}, which keeps the historical rule: the shared workspace
     * init is included only when the working directory is the project root. {@code /cd}
     * never calls this.
     */
    @Override
    public NaruTask runInitHooks(String trigger) {
        boolean forceWorkspace = NaruEvent.SESSION_DIR_CHANGE.equals(trigger);
        NPath hookBase = forceWorkspace ? session.sessionDir() : workingDir;
        _prependInitHooks(forceWorkspace, hookBase);
        return this;
    }


    private class MyNExprVarResolver implements NExprVarResolver {
        @Override
        public NOptional<NExprVar> getVar(String varName, NExprContext context) {
            return NOptional.of(NExprVar.ofVar(varName,
                    // expressions are value code: nuts' operators branch on Number/String, and an
                    // element operand matches neither, which would sort `attempts < 3` by class
                    // name instead of by the number the variable holds
                    a -> NaruUtils.plainValue(resolveVariable(varName).orNull()),
                    (a, v) -> setVariable(varName, NElement.of(a))
            ));
        }
    }

    public void setVariable(String key, NElement value) {
        NaruTaskFrame ctx = frame();
        if (ctx != null) {
            boolean inheritVars = ctx.isInheritVars();
            NOptional<NElement> k = ctx.getParam(key);
            if (k.isPresent()) {
                return;
            }
            k = ctx.getLocalVar(key);
            if (k.isPresent()) {
                ctx.setLocalVar(key, value);
                return;
            }
            if (inheritVars) {
                for (int i = frames.size() - 2; i >= 0; i--) {
                    ctx = frames.get(i);
                    NOptional<NElement> k2 = ctx.getParam(key);
                    if (k2.isPresent()) {
                        ctx.setLocalVar(key, value);
                        return;
                    }
                    if (!ctx.isInheritVars()) {
                        break;
                    }
                }
            }
            NOptional<NElement> s = getTaskEnv(key, false);
            if (s.isPresent()) {
                setTaskEnv(key, value);
            } else {
                s = session().getSessionEnv(key);
                if (s.isPresent()) {
                    session().setSessionEnv(key, value);
                } else {
                    ctx.setLocalVar(key, value);
                }
            }
        } else {
            setTaskEnv(key, value);
        }
    }

    @Override
    public NaruTask unsetTaskEnv(String key) {
        if (env.containsKey(key)) {
            env.remove(key);
            fireChanged();
        }
        return this;
    }

    @Override
    public NaruTask setTaskEnv(String key, NElement value) {
        if (env.containsKey(key) && Objects.equals(env.get(key).get(), value)) {
            return this;
        }
        env.put(key, NOptional.ofNullable(value));
        fireChanged();
        return this;
    }

    @Override
    public NOptional<NElement> getTaskEnv(String key, boolean inherited) {
        if (env.containsKey(key)) {
            return NOptional.ofNullable(env.get(key).get());
        }
        if (inherited) {
            // the inherited half of the chain: the session lookup itself walks
            // session env, then the per-process agent env, then the project settings
            return session().getSessionEnv(key, true);
        }
        return NOptional.ofNamedEmpty(key);
    }

    @Override
    public NOptional<NElement> resolveVariable(String key) {
        if ("_".equals(key)) {
            // '_' is the alias of lastResult: resolve through the same channel all
            // result-producing directives publish into (they set both the task env
            // entry "lastResult" and the frame-local lastResult).
            return resolveVariable("lastResult");
        }
        NaruTaskFrame ctx = frame();
        boolean inherit = ctx != null && ctx.isInheritVars();
        if (ctx != null) {
            NOptional<NElement> k = ctx.getParam(key);
            if (k.isPresent()) {
                return k;
            }
            NOptional<NElement> s = ctx.getLocalVar(key);
            if (s.isPresent()) {
                return s;
            }
            if (inherit) {
                for (int i = frames.size() - 1; i >= 0; i--) {
                    ctx = frames.get(i);
                    k = ctx.getParam(key);
                    if (k.isPresent()) {
                        return k;
                    }
                    s = ctx.getLocalVar(key);
                    if (s.isPresent()) {
                        return s;
                    }
                    if (!ctx.isInheritVars()) {
                        break;
                    }
                }
            }
        }
        return getTaskEnv(key, true);
    }


    @Override
    public NaruTask pushStatementModelCall(String prompt) {
        addStatement(NaruStatementHelper.ofModelCall(prompt));
        return this;
    }

    @Override
    public NExprVarResolver varResolver() {
        return new MyNExprVarResolver();
    }

    @Override
    public NExprContextBuilder expressionBuilder() {
        return NaruExprs.runtimeBuilder(varResolver())
                .literalMapper((value, context) -> {
                    if (value instanceof NExprLiteralNode && ((NExprLiteralNode) value).value() instanceof String) {
                        return context.ofDollarInterpolatedString((String) ((NExprLiteralNode) value).value());
                    }
                    return value;
                })
                ;
    }

    @Override
    public NElement evalExpression(String condition) {
        NExprContext ctx = expressionBuilder().build();
        NOptional<NExprNode> n = ctx.parse(condition);
        if (!n.isPresent()) {
            throwError(NMsg.ofC("Error parsing expression '%s'", condition));
        }
        try {
            NOptional<NElement> eval = n.get().eval(ctx).map(x->NElement.of(x));
            if (!eval.isPresent()) {
                throwError(NMsg.ofC("Error evaluating expression '%s'", condition));
                return null;
            }
            return eval.get();
        } catch (Exception e) {
            throwError(NMsg.ofC("Error evaluating expression '%s'", condition));
            return null;
        }
    }

    @Override
    public String expandString(String condition) {
        NExprContext ctx = NaruExprs.runtimeBuilder(varResolver()).build();
        try {
            return ctx.ofTemplate().withBashStyle().compile(condition).runString();
        } catch (Exception e) {
            throwError(NMsg.ofC("Error evaluating expression '%s'", condition));
            return condition;
        }
    }


    @Override
    public NOptional<List<NaruStatement>> parseFile(NPath path) {
        List<NaruStatement> list = new ArrayList<>();
        if (path.isFile()) {
            for (String line : path.lines().toList()) {
                NOptional<NaruStatement> li = parseStatement(line);
                if (li.isPresent()) {
                    list.add(li.get());
                }
            }
        }
        return NOptional.of(list);
    }


    @Override
    public NOptional<NaruStatement> parseStatement(String line) {
        if (line == null) {
            return NOptional.of(new NaruNopStmt());
        }
        String raw = line;
        line = line.trim();
        // script-level buffering: raw lines between "/buffer on" and "/buffer off"
        // are accumulated verbatim (blank lines and indentation included) and
        // emitted as ONE model prompt statement, so a multi-line prompt can be
        // written naturally (only the outer "/buffer on/off" markers are parsed).
        if (line.equals("/buffer off")) {
            List<String> buf = this.pendingBuffer;
            this.pendingBuffer = null;
            return buf == null || buf.isEmpty()
                    ? NOptional.of(new NaruNopStmt())
                    : NOptional.of(NaruStatementHelper.ofModelCall(String.join("\n", buf)));
        }
        if (this.pendingBuffer != null) {
            this.pendingBuffer.add(raw);
            return NOptional.of(new NaruNopStmt());
        }
        if (line.equals("/buffer on")) {
            this.pendingBuffer = new ArrayList<>();
            return NOptional.of(new NaruNopStmt());
        }
        if (NBlankable.isBlank(line)) {
            return NOptional.of(new NaruNopStmt());
        }
        if (line.startsWith("#") || line.startsWith("//")) {
            return NOptional.of(new NaruNopStmt());
        }
        if (line.startsWith("/")) {
            NOptional<NaruStatement> a = parseAsDirectiveStatement(line);
            if (!a.isPresent()) {
                addHistory(NaruMessage.directive(NMsg.ofC("ERROR: Unknown directive '" + line + "'. Available tools: " + session().registry().directives().keySet()).asError()));
            }
            return a;
        }
        Pattern LINE_PATTERN = Pattern.compile("^(\\d+)(?:\\s+(.*))?$");
        Matcher m = LINE_PATTERN.matcher(line);
        if (m.matches()) {
            int num = Integer.parseInt(m.group(1));
            String content = m.group(2) != null ? m.group(2).trim() : "";
            return NOptional.of(new NaruSetRoutineLineStmt(num, content));
        }

        LINE_PATTERN = Pattern.compile("^[+](\\d+)(?:\\s+(.*))?$");
        m = LINE_PATTERN.matcher(line);
        if (m.matches()) {
            int num = Integer.parseInt(m.group(1));
            String content = m.group(2) != null ? m.group(2).trim() : "";
            return NOptional.of(new NaruAppendRoutineLineStmt(num, content));
        }
        if (line.startsWith("+")) {
            String content = line.substring(1).trim();
            return NOptional.of(new NaruAppendRoutineLineStmt(0, content));
        }
        return NOptional.of(NaruStatementHelper.ofModelCall(line));
    }

    @Override
    public NPath resolve(String path) {
        if (NBlankable.isBlank(path)) return workingDir;
        NPath p = NPath.of(path);
        return p.isAbsolute() ? p : workingDir.resolve(p).normalize();
    }

    @Override
    public NaruResponse chat(NaruModelConfig modelKey, NaruModelRequest request) {
        List<NaruModelConfig> chain = NaruModelRouter.candidates(this, modelKey);
        RuntimeException last = null;
        for (int i = 0; i < chain.size(); i++) {
            NaruModelConfig candidate = chain.get(i);
            try {
                NaruResponse response = chatOnce(candidate, request);
                if (i > 0) {
                    addHistory(NaruMessage.engine(NMsg.ofC("model fallback: using %s", candidate.key()).asWarning()));
                }
                return response;
            } catch (RuntimeException e) {
                last = e;
                if (i + 1 < chain.size() && NaruModelRouter.isRetryable(e)) {
                    addHistory(NaruMessage.engine(NMsg.ofC(
                            "model %s failed (%s); falling back to %s",
                            candidate.key(), e.getMessage(), chain.get(i + 1).key()).asWarning()));
                    continue;
                }
                throw e;
            }
        }
        if (last != null) throw last;
        throw new IllegalStateException("no model candidates configured");
    }

    private NaruResponse chatOnce(NaruModelConfig modelKey, NaruModelRequest request) {
        // An interrupt raised before this call is spent: it belonged to whatever
        // was running when the user pressed it, not to a request that has not
        // gone out yet. From here on, the flag means "stop THIS call".
        interruptRequested = false;
        // Fail closed before the transport exists: a filter (an offline test pinned to
        // local ollama, a host restricted to approved providers) must be able to stop a
        // paid call even when the model was set directly and therefore never went through
        // the filtered catalog. Unlike the catalog decision, here the task is in context.
        if (modelKey != null && !session().registry().isModelAllowed(modelKey.key(), this)) {
            throw new NaruModelDeniedException(modelKey.key());
        }
        if (modelKey != null) {
            NaruResource resource = NaruResource.model(modelKey.provider(), modelKey.model());
            NaruAccessDecision access = NaruAccessGuard.check(this, resource, NaruAction.CALL);
            if (!access.allowed()) {
                boolean approved = access.requiresApproval()
                        && NaruAccessGuard.consumeApproval(this, resource, NaruAction.CALL);
                if (!approved) {
                    if (access.requiresApproval()) {
                        NaruAccessGuard.requestApproval(this, resource, NaruAction.CALL, access);
                    }
                    throw new net.thevpc.naru.api.access.NaruAccessDeniedException(access);
                }
            }
        }
        NChronometer chronometer = NChronometer.of();
        NaruModelProtocol protocol = session().registry().protocol(modelKey, session()).get();
        // Refuse a tail no model can continue from before the transport is touched: a
        // provider would otherwise answer with a 400 that names a wire format rather
        // than the message at fault. The protocol decides what it can accept, so a
        // stricter one overrides validateTail and its reason is the one reported.
        NOptional<String> tailProblem = protocol.validateTail(request == null ? null : request.messages());
        if (tailProblem.isPresent()) {
            throw new NaruInvalidHistoryException(String.valueOf(modelKey), tailProblem.get());
        }
        for (NaruSessionExtension ext : session().registry().sessionExtensions()) {
            String refusal = null;
            try {
                refusal = ext.refuseModelRequest(this);
            } catch (Exception ex) {
                session().log(NaruLogMode.SCRIPT, NMsg.ofC(
                        "session extension '%s' failed on model pre-flight: %s",
                        ext.name(), ex.getMessage()));
            }
            if (refusal != null && !refusal.isBlank()) {
                throw new NIllegalStateException(NMsg.ofC("%s", refusal));
            }
        }
        NaruResponse r;
        responseStreamed = false;
        reasoningStreamed = false;
        if (isStreamingEnabled(protocol)) {
            // Both channels are drawn as they arrive. The answer is included: a
            // non-thinking model produces no thinking at all, so streaming only the
            // reasoning would mean the user watches a blank terminal and then gets
            // the whole answer at once, which is precisely the complaint streaming
            // exists to fix.
            //
            // Fragments are marked as already shown, so the statement that made this
            // call does not log the same answer a second time when it is complete.
            AtomicBoolean sawAnswer = new AtomicBoolean();
            NaruStreamCollector collector = new NaruStreamCollector(
                    () -> isKillRequested() || interruptRequested);
            java.util.EnumSet<NaruLogMode> open = java.util.EnumSet.noneOf(NaruLogMode.class);
            NaruLogMode[] current = {null};
            collector.addDelegate(chunk -> {
                String text = chunk.text();
                if (text == null || text.isEmpty()) {
                    return;
                }
                // tool calls are shown by the statement that runs them; drawing
                // their fragments here would duplicate a structured result as
                // unparsed prose
                NaruLogMode mode;
                if (chunk.kind() == NaruChunkKind.THINKING) {
                    reasoningStreamed = true;
                    mode = NaruLogMode.MODEL_THINKING;
                } else if (chunk.kind() == NaruChunkKind.ANSWER) {
                    sawAnswer.set(true);
                    mode = NaruLogMode.MODEL_RESPONSE;
                } else {
                    return;
                }
                // a channel that stops must be closed before the next one starts,
                // or reasoning runs straight into the reply
                if (current[0] != null && current[0] != mode) {
                    logStream(current[0], NMsg.ofC(""), true);
                    open.remove(current[0]);
                }
                current[0] = mode;
                open.add(mode);
                logStream(mode, NMsg.ofC("%s", text), false);
            });
            try {
                r = protocol.chatStream(request, NaruModelContext.of(this), collector);
            } finally {
                // close whatever is still open, even if the call failed: a dangling
                // half-drawn line swallows whatever is printed next
                for (NaruLogMode mode : open) {
                    logStream(mode, NMsg.ofC(""), true);
                }
                open.clear();
                responseStreamed = sawAnswer.get();
            }
        } else {
            r = protocol.chat(request, NaruModelContext.of(this));
        }
        // Announce what the provider reported, cache accounting included: the response
        // carries cacheWrite/cacheRead counts, and dropping them here is what used to make
        // every cached session look like a cold one in /stats. -1 means the provider does
        // not report cache accounting at all, and is passed through unchanged so a
        // consumer can tell "no cache" from "not measured".
        ((NaruSessionImpl) session()).reportModelCallUsage(
                this,
                modelKey.key(),
                r.getPromptTokens(),
                r.getEvalTokens(),
                r.getCacheWriteTokens(),
                r.getCacheReadTokens(),
                r.getThinkingTokens(),
                // The task's labels live on the task and the consumer reads them from there;
                // an ordinary conversation call adds nothing per call. A titling call, which
                // has no task of its own, is the case this argument exists for.
                Map.of(),
                chronometer.stop().duration()
        );
        ((NaruSessionImpl) session()).fireModelCall(
                this,
                modelKey.key(),
                request,
                r,
                chronometer.stop().duration()
        );
        return r;
    }

    @Override
    public boolean isResponseStreamed() {
        return responseStreamed;
    }

    private void logStream(NaruLogMode mode, NMsg fragment, boolean end) {
        session().logStream(mode, fragment, end, id());
    }

    /**
     * Whether this call may be streamed.
     *
     * <p>Gated on the provider's declared capability, then on an explicit opt-out
     * so a provider whose stream is broken -- or a user who needs the exact
     * batched bytes for a test -- can turn it off without a code change. Without
     * that escape hatch a bad stream takes the whole REPL with it.
     */
    private boolean isStreamingEnabled(NaruModelProtocol protocol) {
        if (protocol.getCapabilities() == null || !protocol.getCapabilities().isStreaming()) {
            return false;
        }
        NElement disabled = session().getSessionEnv("model.noStream").orNull();
        if (disabled == null) {
            disabled = session().agent().env().get("model.noStream").orNull();
        }
        if (disabled!=null) {
            NOptional<Boolean> booleanValue = disabled.asBooleanValue();
            if (booleanValue.isPresent()) {
                return !booleanValue.get();
            }
        }
        return disabled == null || !Boolean.parseBoolean(disabled.toString());
    }

    List<MarkdownWithHeader> loadLoadModelAgentInfos(NaruSource... sources) {
        String[] agentFileNames = resolveModelAgentFileNames();
        HashSet<NaruSource> sourcesOk = new HashSet<>();
        if (sources != null) {
            for (NaruSource s : sources) {
                if (s != null) {
                    sourcesOk.add(s);
                }
            }
        }
        List<MarkdownWithHeader> toLoad = new ArrayList<>();
        for (String fileName : agentFileNames) {
            if (sourcesOk.contains(NaruSource.CLASSPATH)) {
                Set<ClassLoader> classLoaders = new LinkedHashSet<>(Arrays.asList(
                        getClass().getClassLoader(),
                        Thread.currentThread().getContextClassLoader()
                ));
                String r = "META-INF/naru/models/" + fileName;
                for (ClassLoader classLoader : classLoaders) {
                    URL u = classLoader.getResource(r);
                    if (u != null) {
                        toLoad.add(MarkdownWithHeader.of(NPath.of(u), NaruSource.CLASSPATH).orNull());
                    }
                }
            }
            if (sourcesOk.contains(NaruSource.USER_HOME)) {
                NPath agents = NPath.ofUserHome().resolve(".naru/models");
                NPath u = agents.resolve(fileName);
                if (u.isRegularFile()) {
                    toLoad.add(MarkdownWithHeader.of(u, NaruSource.USER_HOME).orNull());
                }
            }
            if (sourcesOk.contains(NaruSource.WORKSPACE)) {
                NPath agents = NPath.of(NStoreKey.ofShared(NId.of("net.thevpc.naru:naru"))).resolve("models");
                NPath u = agents.resolve(fileName);
                toLoad.add(MarkdownWithHeader.of(u, NaruSource.WORKSPACE).orNull());
            }
            NPath workingDir = this.workingDir == null ? sessionDir : this.workingDir;
            if (sourcesOk.contains(NaruSource.PROJECT) || sourcesOk.contains(NaruSource.FOLDER)) {
                if (!workingDir.startsWith(sessionDir)) {
                    if (sourcesOk.contains(NaruSource.PROJECT)) {
                        NPath u = sessionDir.resolve(".naru/models").resolve(fileName);
                        toLoad.add(MarkdownWithHeader.of(u, NaruSource.PROJECT).orNull());
                    }
                } else {
                    List<NPath> dirs = new ArrayList<>();
                    NPath p = workingDir;
                    while ((p != null && (p.equals(sessionDir) || p.startsWith(sessionDir)))) {
                        dirs.add(p);
                        if (p.equals(sessionDir)) break;
                        p = p.parent();
                    }
                    // reverse: sessionDir first, workingDir last (specific wins)
                    Collections.reverse(dirs);
                    for (NPath dir : dirs) {
                        NPath u = dir.resolve(".naru/models").resolve(fileName);
                        if (u.isRegularFile()) {
                            if (dir.equals(sessionDir)) {
                                toLoad.add(MarkdownWithHeader.of(u, NaruSource.PROJECT).orNull());
                            } else {
                                toLoad.add(MarkdownWithHeader.of(u, NaruSource.FOLDER).orNull());
                            }
                        }
                    }
                }
            }
        }
        return toLoad.stream().filter(Objects::nonNull).collect(Collectors.toList());
    }

    private String[] resolveModelAgentFileNames() {
        List<String> a = new ArrayList<>();
        a.add("default.md");
        NaruModelConfig mm = model();
        if (mm == null) {
            return new String[0];
        }
        String m = mm.model();
        String modelBase;
        String modelTag;
        if (m.indexOf(':') > 0) {
            modelBase = m.substring(0, m.indexOf(':'));
            modelTag = m.substring(m.indexOf(':') + 1);
        } else {
            modelBase = m;
            modelTag = "";
        }
        a.add(modelBase + ".md");
        if (!modelTag.isEmpty()) {
            a.add(modelBase + "@" + modelTag + ".md");
        }
        return a.toArray(new String[0]);
    }

    private List<NaruMessage> loadAgentFolder(NPath folder, String[] agentFileNames, NaruSource source) {
        List<NaruMessage> all = new ArrayList<>();
        if (folder.isDirectory()) {
            StringBuilder sb = new StringBuilder();
            Set<String> validNames = new TreeSet<>();
            for (String agentFileName : agentFileNames) {
                tryLoadAgentFile(folder.resolve(".naru/agents/" + agentFileName), sb, validNames);
                tryLoadAgentFile(folder.resolve(".naru/local/agents/" + agentFileName), sb, validNames);
            }
            String u = sb.toString().trim();
            String folderName = folder.name();
            if (NBlankable.isBlank(folderName)) {
                folderName = "Root Workspace";
            }
            if (!u.isEmpty()) {
                all.add(NaruMessage.user(
                        "### WORKSPACE CONTEXT OVERRIDE (" + folderName + "):\n" + u
                ).setSource(source).setSourceName(validNames.size() == 1 ? validNames.stream().findFirst().get() : validNames.toString()));
            }
        }
        return all;
    }

    private void tryLoadAgentFile(NPath a, StringBuilder sb, Set<String> validNames) {
        if (a.isRegularFile()) {
            ((NaruSessionImpl) session)._reportUsing(a);
            String content = a.readString().trim();
            if (!NBlankable.isBlank(content)) {
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') {
                    sb.append("\n");
                }
                validNames.add(a.toString());
                sb.append(content);
            }
        }
    }

    public List<NaruStatement> loadDirectivesFile(NPath path) {
        List<NaruStatement> a = new ArrayList<>();
        if (path.isRegularFile()) {
            ((NaruSessionImpl) session)._reportUsing(path);
            for (String line : path.lines()) {
                line = line.trim();
                if (!line.startsWith("#") && !line.isEmpty()) {
                    a.add(parseStatement(line).get());
                }
            }
        }
        return a;
    }

    @Override
    public NaruTask setWorkingDir(NPath workingDir) {
        NPath nf = workingDir.toAbsolute(this.workingDir).normalize();
        if (!nf.equals(this.workingDir)) {
            this.workingDir = nf;
            NaruSessionImpl s = (NaruSessionImpl) session;
            if (s.isInitOnCdEnabled()) {
                // Deprecated pre-WP7 behaviour: changing directory ran that directory's
                // init hooks. It is kept behind a flag with a warning so existing setups
                // migrate at their own pace; the default is pure navigation.
                s.warnInitOnCdDeprecated();
                _prependInitHooks(false, this.workingDir);
            }
            fireChanged();
        }
        return this;
    }

    @Override
    public NaruTask releaseStepPermit() {
        stepPermit.release();
        return this;
    }

    @Override
    public NaruTask acquireStepPermit() {
        try {
            stepPermit.acquire();
        } catch (InterruptedException e) {
            //throw new RuntimeException(e);
        }
        return this;
    }

    @Override
    public NMsg pendingPrompt() {
        return pendingPrompt;
    }

    @Override
    public NaruTask fireEvent(String eventType, Map<String, NElement> args, NaruEventTarget target, NaruRetentionPolicy retention) {
        NaruEvent event = new NaruEvent(
                eventType, args,
                id(),
                parentId,
                Instant.now(),
                target != null ? target : NaruEventTargets.ofEveryone(),
                retention != null ? retention : NaruRetentionPolicies.ofForever()
        );
        session.eventLog().append(event);

        return this;
    }


    @Override
    public NaruTask sleep(NDuration duration) {
        long millis = duration == null ? 0L : Math.max(0L, duration.toMillis());
        if (millis <= 0L) {
            return this;
        }
        // Inside a scheduler tick, park the task instead of blocking the worker:
        // a stop-the-world save or hibernate must not wait out a /sleep, and other
        // tasks keep running. The scheduler wakes the task when the delay expires.
        if (status == NaruTaskStatus.RUNNING && session.scheduler() instanceof NaruSchedulerImpl scheduler) {
            scheduler.sleep(this, duration);
            return this;
        }
        // Called directly from outside a tick: preserve the synchronous contract of
        // the public API while still noticing cancellation and restoring interrupt state.
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(millis);
        while (!isKillRequested() && !status.isCompleted()) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0L) {
                break;
            }
            try {
                java.util.concurrent.TimeUnit.NANOSECONDS.sleep(
                        Math.min(remaining, java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(50)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return this;
    }

    @Override
    public NaruTask addAwaitReceived(NaruEvent event) {
        awaitReceived.add(event);
        return this;
    }

    @Override
    public NaruTask subscribe(String eventType, NaruEventSubscription subscription) {
        eventType = NStringUtils.stripToNull(eventType);
        if (eventType != null) {
            if (subscription == null) {
                eventSubscriptions.remove(eventType);
            } else {
                NAssert.requireNamedNonBlank(subscription.routineName(), "routineName");
                eventSubscriptions.put(eventType, subscription);
            }
        }
        return this;
    }


    @Override
    public NOptional<NaruRoutine> editRoutine() {
        String e = editRoutineName();
        if (e == null) {
            return NOptional.ofNamedEmpty("routine");
        }
        return session.routine(e, this, true);
    }

    @Override
    public String editRoutineName() {
        NaruTaskFrame f = frame();
        if (f != null) {
            String s = f.editRoutine();
            if (NBlankable.isBlank(s)) {
                s = f.runningRoutine();
            }
            return NStringUtils.stripToNull(s);
        }
        return null;
    }

    @Override
    public NOptional<NaruRoutine> useRoutine(String name) {
        NaruTaskFrame f = frame();
        if (f != null) {
            f.editRoutine(NStringUtils.strip(name));
        }
        String ern = editRoutineName();
        if (ern == null) {
            return NOptional.ofNamedEmpty(NMsg.ofC("routine %s", NStringUtils.firstNonBlankStripped(name, "self")));
        }
        return session.routine(ern, this, true);
    }

    @Override
    public void setRoutineLine(int index, String name) {
        NaruRoutine r = editRoutine().get();
        r.putLine(index, name);
    }

    @Override
    public void appendRoutineLine(int increment, String name) {
        NaruRoutine r = editRoutine().get();
        r.appendLine(increment, name);
    }

    @Override
    public Map<String, NElement> getTaskEnv() {
        // Collected by hand rather than with Collectors.toMap, which throws on a null value:
        // an entry may legitimately hold NOptional.empty (a variable explicitly set to
        // nothing), and a snapshot of the environment must not blow up on it. Insertion
        // order is preserved too, which matters when this is presented as a task's output.
        Map<String, NElement> out = new LinkedHashMap<>();
        for (Map.Entry<String, NOptional<NElement>> entry : env.entrySet()) {
            out.put(entry.getKey(), entry.getValue() == null ? null : entry.getValue().orNull());
        }
        return out;
    }

    @Override
    public void call(String cmdline) {
        NCmdLine cmd = NCmdLine.of(cmdline);
        if (cmd.isEmpty()) {
            this.throwError(NMsg.ofC("Error statement: routine name is required"));
            return;
        }
        String cc = cmd.next().get().image();
        Map<String, NElement> params = new LinkedHashMap<>();
        while (!cmd.isEmpty()) {
            NArg aa = cmd.next().get();
            if (aa.value() == null || NBlankable.isBlank(aa.key())) {
                this.throwError(NMsg.ofC("routine inputs must be named as name=value; got '%s'", aa.image()));
                return;
            }
            params.put(aa.key(), NElement.of(aa.stringValue()));
        }
        NaruTaskFrame ff = this.pushFrame(cc, false);
        if (ff == null) {
            return;
        }
        for (Map.Entry<String, NElement> entry : params.entrySet()) {
            ff.setParam(entry.getKey(), entry.getValue());
        }
    }

    @Override
    public void addResultMessage(NMsg msg) {
        if (msg.isError()) {
            this.addHistory(NaruMessage.engine(msg));
            this.frame().lastResult(NaruStmtResult.ofError(NElement.of(msg.toString())));
        } else {
            this.addHistory(NaruMessage.engine(msg));
            this.frame().lastResult(NaruStmtResult.ofSuccess(NElement.of(msg.toString())));
        }
    }
}
