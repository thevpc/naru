package net.thevpc.naru.api.model;

import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.util.NLiteral;
import net.thevpc.nuts.util.NOptional;

/**
 * Resolves whether reasoning ("thinking") is switched on for a task.
 *
 * <p>Tri-state on purpose. Unset is not the same as {@code false}: unset means
 * "let the model decide", which for a provider that reports a reasoning model is
 * {@code think:true} and for one that does not is no flag at all. Collapsing that
 * into a boolean would either make reasoning impossible to turn on for a capable
 * model, or make it impossible to turn off for one that reasons regardless.
 *
 * <p>So the setting only speaks when it is set, and the two consumers each have a
 * different fallback:
 *
 * <ul>
 *   <li>the wire -- {@link #find(NaruModelContext)} and let the protocol decide what
 *       explicit {@code false} means on that provider's API;</li>
 *   <li>the {@code think} tool -- {@link #isEnabled(NaruTask)}, where unset means
 *       enabled and only an explicit {@code false} hides the tool.</li>
 * </ul>
 */
public final class NaruThinkingConfig {

    /**
     * Configuration key, read through {@link NaruTaskConfig} so it obeys the same
     * task/session/sessiondir/system-property precedence as every other setting.
     */
    public static final String THINKING_KEY = "model.thinking";

    private NaruThinkingConfig() {
    }

    /**
     * The configured value, or empty when no scope sets it.
     *
     * <p>A value that is present but not a boolean is reported as absent rather
     * than guessed at: {@code model.thinking=maybe} must not silently read as
     * {@code false} and quietly switch reasoning off.
     */
    public static NOptional<Boolean> find(NaruTask task) {
        return find(NaruModelContext.of(task));
    }

    /**
     * The boolean view of the setting, kept because existing callers ask "is
     * thinking on" rather than "what did the user ask for".
     *
     * <p>{@code true}/{@code false} remain accepted for old files. The neutral
     * forms are read through {@link #findSetting(NaruModelContext)}; an unparseable
     * literal is reported as absent, never guessed at.
     */
    public static NOptional<Boolean> find(NaruModelContext context) {
        NOptional<NaruThinkingSetting> setting = findSetting(context);
        if (setting == null || !setting.isPresent()) {
            return NOptional.ofNamedEmpty(NMsg.ofC("'%s' is not set in any scope", THINKING_KEY));
        }
        return NOptional.of(setting.get().form() != NaruThinkingSetting.Form.OFF);
    }

    /**
     * The neutral setting, or empty when no scope defines one.
     *
     * <p>An absent value and a stored {@code default} are different storage states
     * with the same meaning: both mean "let the model decide". The caller that
     * needs the source asks {@link NaruTaskConfig#resolve} separately.
     */
    public static NOptional<NaruThinkingSetting> findSetting(NaruTask task) {
        return findSetting(NaruModelContext.of(task));
    }

    public static NOptional<NaruThinkingSetting> findSetting(NaruModelContext context) {
        NOptional<NaruThinkingSetting.Stored> stored = findStored(context);
        return stored.isPresent() ? NOptional.of(stored.get().setting()) : NOptional.ofNamedEmpty("thinking");
    }

    /**
     * The stored setting plus any warning produced by reading a legacy or
     * invalid value. Missing/blank is empty; an unreadable value is
     * {@code default} with a warning, never an exception and never silently a
     * different setting.
     */
    public static NOptional<NaruThinkingSetting.Stored> findStored(NaruModelContext context) {
        NOptional<NElement> raw = context == null ? null : context.config(THINKING_KEY);
        if (raw == null || !raw.isPresent()) {
            return NOptional.ofNamedEmpty(NMsg.ofC("'%s' is not set in any scope", THINKING_KEY));
        }
        NElement element = raw.orNull();
        if (element == null || element.isNull()) {
            return NOptional.ofNamedEmpty(NMsg.ofC("'%s' is null", THINKING_KEY));
        }
        String text = NaruTaskConfig.toText(element);
        if (element.isBoolean()) {
            return NOptional.of(new NaruThinkingSetting.Stored(
                    Boolean.TRUE.equals(element.asBooleanValue().orNull())
                            ? NaruThinkingSetting.AUTO : NaruThinkingSetting.OFF, null));
        }
        return NOptional.of(NaruThinkingSetting.parseStored(text));
    }

    /**
     * Whether thinking is on, including a model-registration default and the
     * capability's {@code thinksByDefault}. Used by the think tool, so a model
     * whose registration defaults to {@code off} does not get a reasoning tool.
     */
    public static boolean isEnabled(NaruTask task) {
        if (task == null || task.model() == null) {
            // No model chosen yet: do not remove a tool because the capability is
            // unknown. This preserves the pre-existing unset behaviour.
            return find(task).orElse(Boolean.TRUE);
        }
        NaruThinkingSetting setting = NaruThinkingSupport.setting(task);
        if (setting.isOff()) {
            return false;
        }
        if (setting.isDefault()) {
            return NaruThinkingSupport.capability(task).thinksByDefault();
        }
        return true;
    }

    /** Whether thinking is on for this call, counting "unset" as on. */
    public static boolean isEnabled(NaruModelContext context) {
        return find(context).orElse(Boolean.TRUE);
    }
}