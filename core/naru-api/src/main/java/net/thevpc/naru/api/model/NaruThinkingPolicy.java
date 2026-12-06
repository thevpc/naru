package net.thevpc.naru.api.model;

import net.thevpc.naru.api.agent.NaruTaskConfig;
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
 */
public enum NaruThinkingPolicy {
    /** Coerce to the nearest supported value and record a warning. */
    LENIENT,
    /** Turn every coercion into an error. */
    STRICT;

    /** Configuration key read through the normal task/session/config chain. */
    public static final String POLICY_KEY = "model.thinking.policy";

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

    public static NaruThinkingPolicy from(NaruModelContext context) {
        NOptional<NElement> value = context == null ? null : context.config(POLICY_KEY);
        return value == null || !value.isPresent() ? LENIENT
                : parse(NaruTaskConfig.toText(value.orNull()));
    }
}
