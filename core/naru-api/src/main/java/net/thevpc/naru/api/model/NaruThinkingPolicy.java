package net.thevpc.naru.api.model;

import net.thevpc.naru.api.agent.NaruEnv;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.agent.NaruVisibility;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.util.NBlankable;
import net.thevpc.nuts.util.NOptional;

import java.util.Locale;

/**
 * What the resolver does when a setting cannot be honoured exactly.
 *
 * <p>Lenient is the default because a user switching model should not have every
 * request fail just because the new model uses a different vocabulary. Strict is
 * for automation that would rather stop than run with something it did not ask
 * for.
 *
 * <p>The policy follows the same configuration chain as every other setting
 * ({@code task > session > global/agent > config > system property > lenient}).
 * A task-level write wins over a session default, and a session default wins over
 * a process-wide value, so an operator can set a strict default globally while a
 * single task opts back into lenient.
 */
public enum NaruThinkingPolicy {
    /** Coerce to the nearest supported value and record a warning. */
    LENIENT,
    /** Turn every coercion into an error. */
    STRICT;

    /** Configuration key read through the normal task/session/config chain. */
    public static final String POLICY_KEY = "model.thinking.policy";

    /** The portable spelling used in env values and display. */
    public String wireName() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * Parses the policy word. An unknown value is not guessed at: it falls back to
     * the documented default, which the caller may surface as it wishes.
     */
    public static NaruThinkingPolicy parse(String value) {
        if (NBlankable.isBlank(value)) {
            return LENIENT;
        }
        switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "lenient":
            case "warn":
                return LENIENT;
            case "strict":
            case "error":
                return STRICT;
            default:
                return LENIENT;
        }
    }

    /** The policy configured for this call, or {@link #LENIENT}. */
    public static NaruThinkingPolicy from(NaruTask task) {
        NOptional<NElement> value = task == null ? null : NaruTaskConfig.find(task, POLICY_KEY);
        return value == null || !value.isPresent() ? LENIENT
                : parse(NaruTaskConfig.toText(value.orNull()));
    }

    /** The policy resolved without a task: session > agent/global > config > property. */
    public static NaruThinkingPolicy from(NaruSession session) {
        NOptional<NElement> value = session == null ? null : NaruTaskConfig.find(session, POLICY_KEY);
        return value == null || !value.isPresent() ? LENIENT
                : parse(NaruTaskConfig.toText(value.orNull()));
    }

    public static NaruThinkingPolicy from(NaruModelContext context) {
        NOptional<NElement> value = context == null ? null : context.config(POLICY_KEY);
        return value == null || !value.isPresent() ? LENIENT
                : parse(NaruTaskConfig.toText(value.orNull()));
    }

    /** Where the effective policy came from: task, session, agent, config, system property or default. */
    public static String source(NaruTask task) {
        NOptional<NaruTaskConfig.Resolved> found = task == null ? null
                : NaruTaskConfig.resolve(task, POLICY_KEY);
        return found != null && found.isPresent() ? found.get().scope() : "default";
    }

    /** Where the effective session/global policy came from. */
    public static String source(NaruSession session) {
        NOptional<NaruTaskConfig.Resolved> found = session == null ? null
                : NaruTaskConfig.resolve(session, POLICY_KEY);
        return found != null && found.isPresent() ? found.get().scope() : "default";
    }

    /** Writes the policy into this task's env; null clears the task override. */
    public static void set(NaruTask task, NaruThinkingPolicy policy) {
        if (task == null) {
            return;
        }
        if (policy == null) {
            task.unsetTaskEnv(POLICY_KEY);
        } else {
            task.setTaskEnv(POLICY_KEY, NElement.ofString(policy.wireName()));
        }
    }

    /** Writes the session policy; null clears it so the global/config fallback applies. */
    public static void setSession(NaruSession session, NaruThinkingPolicy policy) {
        if (session == null) {
            return;
        }
        if (policy == null) {
            session.unsetSessionEnv(POLICY_KEY);
        } else {
            session.setSessionEnv(POLICY_KEY, NElement.ofString(policy.wireName()));
        }
    }

    /** Writes the process-wide (agent env) policy; null clears it. */
    public static void setGlobal(NaruWorkspace workspace, NaruThinkingPolicy policy) {
        if (workspace == null) {
            return;
        }
        NaruEnv env = workspace.agentEnv();
        if (env == null) {
            return;
        }
        env.put(POLICY_KEY, policy == null ? null : NElement.ofString(policy.wireName()),
                NaruVisibility.PRIVATE);
    }
}
