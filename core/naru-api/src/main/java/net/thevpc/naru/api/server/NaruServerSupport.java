package net.thevpc.naru.api.server;

import net.thevpc.naru.api.agent.NaruBusyPolicy;
import net.thevpc.naru.api.agent.NaruInput;
import net.thevpc.naru.api.agent.NaruInteraction;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruSessionBuilder;
import net.thevpc.naru.api.agent.NaruSessionHandle;
import net.thevpc.naru.api.agent.NaruTurn;
import net.thevpc.naru.api.agent.NaruTurnResult;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.util.NBlankable;
import net.thevpc.nuts.util.NOptional;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/** Shared turn execution used by the HTTP, ACP and IDE adapters. */
final class NaruServerSupport {

    /** Server-wide tool tags, read from agent/session env, system property or NARU_SERVER_TAGS. */
    static final String TAGS_KEY = "naru.server.tags";

    /**
     * The default capability floor for server-built coding sessions. A bare task has no tags
     * and therefore sees no tools (the tag gate is fail-closed); the web/ACP/IDE adapters are
     * authenticated operator surfaces, so they default to the full dev-harness vocabulary
     * when the installed modules provide it. Set {@code naru.server.tags=none} to start with a
     * text-only assistant or a comma-separated list to narrow the surface.
     */
    static final List<String> DEFAULT_TAGS = List.of(
            "fs", "write", "exec", "network", "ai", "routine",
            "dev", "java", "git", "semantic", "index", "tags", "plan", "skills", "mcp"
    );

    private NaruServerSupport() {
    }

    private static final class NoopInteraction implements NaruInteraction {
    }

    private static NaruSessionBuilder builder(NaruWorkspace workspace, NaruModelConfig model, String id,
                                              NPath workingDir, NaruInteraction interaction) {
        NaruSessionBuilder b = workspace.newSession()
                .id(id)
                .interactive()
                .interaction(interaction == null ? new NoopInteraction() : interaction)
                .hibernateAfter(Duration.ZERO)
                .maxLiveSessions(1000)
                .busy(NaruBusyPolicy.QUEUE);
        if (workingDir != null) {
            b.sessionDir(workingDir);
        }
        NaruTaskSpec spec = NaruTaskSpec.of().name("chat");
        if (model != null) spec.model(model.key().toString());
        java.util.List<String> tags = toolTags(workspace);
        if (!tags.isEmpty()) spec.toolTags(tags);
        b.task(spec);
        return b;
    }

    /** Tags granted to tasks created by the built-in server adapters. */
    static List<String> toolTags(NaruWorkspace workspace) {
        NElement configured = firstValue(workspace,
                TAGS_KEY, "server.tags");
        if (configured == null) {
            String sys = System.getProperty(TAGS_KEY);
            if (NBlankable.isBlank(sys)) sys = System.getenv("NARU_SERVER_TAGS");
            if (!NBlankable.isBlank(sys)) configured = NElement.of(sys);
        }
        if (configured == null || configured.isNull()) {
            return DEFAULT_TAGS;
        }
        List<String> parsed = parseTags(configured);
        return parsed;
    }

    private static NElement firstValue(NaruWorkspace workspace, String... keys) {
        if (workspace == null) return null;
        for (String key : keys) {
            for (net.thevpc.naru.api.agent.NaruEnv env : new net.thevpc.naru.api.agent.NaruEnv[]{
                    workspace.agentEnv(), workspace.env()}) {
                if (env == null) continue;
                try {
                    NOptional<NElement> v = env.get(key);
                    if (v != null && v.isPresent()) {
                        NElement el = v.get();
                        if (el != null && !el.isNull()) return el;
                    }
                } catch (RuntimeException ignored) {
                }
            }
        }
        return null;
    }

    private static List<String> parseTags(NElement el) {
        List<String> out = new ArrayList<>();
        String text = el.asStringValue().orNull();
        if (text != null) {
            String t = text.trim();
            if (t.equalsIgnoreCase("none") || t.equalsIgnoreCase("off") || t.equals("-")) {
                return out;
            }
            if (t.equalsIgnoreCase("all") || t.equalsIgnoreCase("default")) {
                return DEFAULT_TAGS;
            }
            for (String part : t.split("[,;\\s]+")) {
                addTag(out, part);
            }
        } else if (el.isAnyArray()) {
            for (NElement item : el.asArray().get().children()) {
                String s = item.asStringValue().orNull();
                if (s != null) {
                    for (String part : s.split("[,;\\s]+")) addTag(out, part);
                }
            }
        }
        return out;
    }

    private static void addTag(List<String> out, String tag) {
        String t = tag == null ? "" : tag.trim();
        if (!t.isEmpty() && !out.contains(t)) out.add(t);
    }

    static NaruTurn submit(NaruWorkspace workspace, NaruModelConfig model, String id,
                           NPath workingDir, NaruInput input, NaruInteraction interaction) throws Exception {
        return submit(workspace, model, id, workingDir, input, interaction, null);
    }

    /**
     * Submits a turn with an optional per-turn model override. The override is applied to the
     * live session's non-completed task(s) before the input is delivered, so it also updates
     * a resumed session whose stored task previously used another model.
     */
    static NaruTurn submit(NaruWorkspace workspace, NaruModelConfig model, String id,
                           NPath workingDir, NaruInput input, NaruInteraction interaction,
                           NaruModelConfig modelOverride) throws Exception {
        NaruSessionHandle handle = builder(workspace, model, id, workingDir, interaction).buildHandle();
        if (modelOverride != null) {
            NaruSession live = handle.openSession();
            for (NaruTask task : live.tasks()) {
                if (task != null && !task.status().isCompleted()) {
                    task.model(modelOverride);
                }
            }
        }
        return handle.submit(input);
    }

    static NaruTurnResult await(NaruWorkspace workspace, NaruModelConfig model, String id,
                                NPath workingDir, NaruInput input, NaruInteraction interaction) throws Exception {
        NaruTurn turn = submit(workspace, model, id, workingDir, input, interaction);
        try {
            return turn.result().get(15, TimeUnit.MINUTES);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception ex) throw ex;
            throw e;
        }
    }

    /** Legacy string-based signature kept for adapters that do not pass request/idempotency keys. */
    static NaruTurnResult await(NaruWorkspace workspace, NaruModelConfig model, String id,
                                NPath workingDir, String text, List<String> images,
                                NaruInteraction interaction) throws Exception {
        return await(workspace, model, id, workingDir, NaruInput.of(text == null ? "" : text, images), interaction);
    }

    /** Opens (or resumes) the live session for a handle id, for host-side inspection/actions. */
    static NaruSession openSession(NaruWorkspace workspace, NaruModelConfig model, String id,
                                   NPath workingDir) {
        NaruSessionHandle handle = builder(workspace, model, id, workingDir, new NoopInteraction()).buildHandle();
        return handle.openSession();
    }

    /**
     * The host-facing pending inputs: real questions such as {@code ask_user}, without the
     * interactive REPL's own readline prompt that appears after every completed turn.
     */
    static List<net.thevpc.naru.api.agent.NaruPendingInput> userFacingPendingInputs(
            List<net.thevpc.naru.api.agent.NaruPendingInput> all) {
        if (all == null || all.isEmpty()) return List.of();
        List<net.thevpc.naru.api.agent.NaruPendingInput> out = new ArrayList<>();
        for (net.thevpc.naru.api.agent.NaruPendingInput p : all) {
            if (p == null) continue;
            String prompt = p.prompt();
            if (prompt != null && prompt.strip().startsWith("なる")) continue;
            out.add(p);
        }
        return out;
    }

    static NElement pendingInputElement(net.thevpc.naru.api.agent.NaruPendingInput p) {
        return NElement.ofObjectBuilder()
                .set("taskId", p.taskId())
                .set("requestId", p.requestId())
                .set("prompt", p.prompt() == null ? "" : p.prompt())
                .build();
    }

    static List<String> stringArray(NElement el) {
        List<String> out = new ArrayList<>();
        if (el == null || !el.isAnyArray()) return out;
        for (NElement item : el.asArray().get()) {
            String s = item.asStringValue().orNull();
            if (s != null) out.add(s);
        }
        return out;
    }
}
