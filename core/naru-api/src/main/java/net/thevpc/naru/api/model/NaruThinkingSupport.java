package net.thevpc.naru.api.model;

import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.scheduler.NaruEvent;
import net.thevpc.naru.api.scheduler.NaruEventTargets;
import net.thevpc.naru.api.scheduler.NaruRetentionPolicies;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.elem.NArrayElementBuilder;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.util.NOptional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The single mutation path for a task's or session's thinking setting.
 *
 * <p>A directive, the desktop control, and a programmatic caller all call
 * {@link NaruTask#thinking(NaruThinkingSetting)} / {@link NaruSession#thinking(NaruThinkingSetting)},
 * which land here. This class validates against the model, persists first, and
 * only then publishes {@link NaruEvent#THINKING_CHANGED}. A no-op change is not
 * persisted and not published, which is what stops a UI echo loop.
 */
public final class NaruThinkingSupport {

    private static final Map<String, String> LAST_WARNING_SIGNATURE = new ConcurrentHashMap<>();

    private NaruThinkingSupport() {
    }

    /**
     * A capability plus where it came from and whether it was available without
     * a probe. For a preset lookup {@code asOf} carries the row's verification
     * date (or null when the row did not state one).
     */
    public record Lookup(NaruThinkingCapability capability, String source, boolean cached, String asOf) {
        public Lookup(NaruThinkingCapability capability, String source, boolean cached) {
            this(capability, source, cached, null);
        }
    }

    /** Max preset age in days before `/thinking` warns; set to 0 or negative to disable. */
    public static final String PRESET_MAX_AGE_DAYS_KEY = "model.thinking.presetMaxAgeDays";
    public static final int DEFAULT_PRESET_MAX_AGE_DAYS = 180;

    /** How far a preset row may age before it is reported as stale. */
    public static int presetMaxAgeDays(NaruTask task) {
        NOptional<NElement> v = task == null ? null : NaruTaskConfig.find(task, PRESET_MAX_AGE_DAYS_KEY);
        if (v == null || !v.isPresent() || v.orNull() == null) {
            return DEFAULT_PRESET_MAX_AGE_DAYS;
        }
        try {
            return Integer.parseInt(NaruTaskConfig.toText(v.orNull()).trim());
        } catch (RuntimeException e) {
            return DEFAULT_PRESET_MAX_AGE_DAYS;
        }
    }

    /** The source label a host shows: {@code preset (as of 2026-12-06)} when a date exists. */
    public static String describeSource(Lookup lookup) {
        if (lookup == null) {
            return "fallback";
        }
        String source = lookup.source() == null || lookup.source().isBlank() ? "fallback" : lookup.source();
        String asOf = lookup.asOf();
        return asOf == null || asOf.isBlank() ? source : source + " (as of " + asOf + ")";
    }

    /**
     * Warn when the matched preset row is older than the configured threshold.
     * Returns null when the capability did not come from a dated preset, the date
     * cannot be read, the threshold is disabled, or the row is still fresh enough.
     */
    public static String presetStaleWarning(NaruTask task) {
        return presetStaleWarning(task, java.time.LocalDate.now());
    }

    static String presetStaleWarning(NaruTask task, java.time.LocalDate today) {
        if (task == null || today == null) {
            return null;
        }
        int maxDays = presetMaxAgeDays(task);
        if (maxDays <= 0) {
            return null;
        }
        Lookup lookup = lookup(task.session(), task.model(), false);
        if (!"preset".equals(lookup.source()) || lookup.asOf() == null || lookup.asOf().isBlank()) {
            return null;
        }
        java.time.LocalDate asOf;
        try {
            asOf = java.time.LocalDate.parse(lookup.asOf().trim());
        } catch (RuntimeException e) {
            return null;
        }
        long age = java.time.temporal.ChronoUnit.DAYS.between(asOf, today);
        if (age <= maxDays) {
            return null;
        }
        return "preset as of " + lookup.asOf() + " is " + age + " days old (threshold "
                + maxDays + "); verify it against the provider";
    }

    /** The capability of the model this task currently resolves. */
    public static NaruThinkingCapability capability(NaruTask task) {
        if (task == null) {
            return NaruThinkingCapability.none();
        }
        return capability(task, task.model());
    }

    public static NaruThinkingCapability capability(NaruTask task, NaruModelConfig model) {
        return lookup(task == null ? null : task.session(), model, false).capability();
    }

    public static NaruThinkingCapability capabilityFor(NaruSession session, NaruModelConfig model) {
        return lookup(session, model, false).capability();
    }

    /**
     * Effective capability, in documented order:
     * explicit registration declaration &gt; provider autodetection (cached) &gt;
     * preset table (built-in + user overrides) &gt; {@code NEVER/NONE}.
     *
     * @param allowProbe when true and nothing is cached, ask the provider; the
     *                   caller must be off the UI thread
     */
    public static Lookup lookup(NaruSession session, NaruModelConfig model, boolean allowProbe) {
        if (model == null || session == null) {
            return new Lookup(NaruThinkingCapability.none(), "fallback", true);
        }
        NaruModelProvider provider = session.registry() == null ? null
                : session.registry().provider(model.provider()).orNull();
        NaruModelRegistration registration = session.registrations() == null
                ? null : session.registrations().get(model.provider());

        // 1. explicit registration declaration always wins
        if (registration != null && registration.thinkingCapability().isPresent()) {
            try {
                NaruThinkingCapability declared = NaruThinkingCapability.parse(registration.thinkingCapability().get());
                return new Lookup(declared, "registration", true);
            } catch (RuntimeException ignored) {
                // write-time validation should have caught it; fall through
            }
        }

        // 2. provider autodetection already in memory
        if (provider != null) {
            try {
                NaruModelCapabilities cached = provider.cachedCapabilities(model.model(),
                        NaruModelContext.of(session)).orNull();
                if (cached != null) {
                    NaruThinkingCapability detected = cached.thinkingCapability();
                    boolean emptyResult = detected.thinkingKind() == NaruThinkingCapability.ThinkingKind.NONE
                            && detected.depthKind() == NaruThinkingCapability.DepthKind.NONE
                            && detected.reasoning() == NaruThinkingCapability.Reasoning.NEVER;
                    // Ollama's /api/show cache is only populated by a successful probe,
                    // so even a no-thinking answer is authoritative. Other providers may
                    // cache a coarse "no idea" and must fall through to the preset table.
                    boolean ollamaProbed = "ollama".equalsIgnoreCase(provider.type());
                    if (!emptyResult || ollamaProbed) {
                        // A provider catalogue that only knows “thinking yes/no” (OpenRouter,
                        // legacy Ollama) must not overrule a more precise preset for that model.
                        if (detected.thinkingKind() == NaruThinkingCapability.ThinkingKind.TOGGLE
                                && detected.depthKind() == NaruThinkingCapability.DepthKind.NONE) {
                            NaruThinkingPresets.Match p = NaruThinkingPresets.forModel(
                                    provider.type(), model.model());
                            if (p != null && (p.capability().thinkingKind()
                                    != NaruThinkingCapability.ThinkingKind.NONE
                                    || p.capability().depthKind()
                                    != NaruThinkingCapability.DepthKind.NONE)) {
                                return new Lookup(p.capability().withWire(p.wire()), "preset", true, p.asOf());
                            }
                        }
                        return withPresetWire(detected, provider.type(), model.model(), "autodetect");
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }

        // 3. data preset table
        String type = provider == null ? model.provider() : provider.type();
        NaruThinkingPresets.Match preset = null;
        if ("custom".equalsIgnoreCase(type) && registration != null
                && registration.protocol().isPresent()) {
            // A generic endpoint's identity is its protocol, so an anthropic or
            // gemini-shaped `custom` registration gets that wire's presets before
            // the generic custom fallback.
            preset = NaruThinkingPresets.forModel(registration.protocol().get(), model.model());
        }
        if (preset == null) {
            preset = NaruThinkingPresets.forModel(type, model.model());
        }
        if (preset == null && registration != null && registration.protocol().isPresent()) {
            preset = NaruThinkingPresets.forModel(registration.protocol().get(), model.model());
        }
        if (preset != null) {
            return new Lookup(preset.capability().withWire(preset.wire()), "preset", true, preset.asOf());
        }

        // 4. probe only when explicitly allowed (model-switch background path)
        if (allowProbe && provider != null) {
            try {
                NaruModelProtocol protocol = provider.getProtocol(model,
                        NaruModelContext.of(session)).orNull();
                if (protocol != null && protocol.getCapabilities() != null) {
                    NaruThinkingCapability c = protocol.getCapabilities().thinkingCapability();
                    if (c.thinkingKind() != NaruThinkingCapability.ThinkingKind.NONE
                            || c.depthKind() != NaruThinkingCapability.DepthKind.NONE
                            || c.reasoning() != NaruThinkingCapability.Reasoning.NEVER) {
                        return withPresetWire(c, type, model.model(), "autodetect");
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }

        // 5. no declaration, no cache, no preset: send nothing. If a provider
        // exists, a background probe may still discover something, so the model
        // switch path treats this as not cached.
        return new Lookup(NaruThinkingCapability.none(), "fallback", provider == null);
    }

    private static Lookup withPresetWire(NaruThinkingCapability capability, String providerType,
                                         String model, String source) {
        if (capability.wire() != null) {
            return new Lookup(capability, source, true);
        }
        NaruThinkingPresets.Match preset = NaruThinkingPresets.forModel(providerType, model);
        String wire = preset == null ? null : preset.wire();
        return new Lookup(wire == null ? capability : capability.withWire(wire), source, true,
                preset == null ? null : preset.asOf());
    }

    /**
     * The current setting, respecting the full precedence:
     * task &gt; session &gt; model registration default &gt; provider default.
     */
    public static NaruThinkingSetting setting(NaruTask task) {
        return readSetting(task).setting();
    }

    private record SettingRead(NaruThinkingSetting setting, String warning) {
    }

    private static SettingRead readSetting(NaruTask task) {
        NOptional<NaruTaskConfig.Resolved> resolved = NaruTaskConfig.resolve(
                task, NaruThinkingConfig.THINKING_KEY);
        if (resolved != null && resolved.isPresent()) {
            NaruThinkingSetting.Stored stored = parseSetting(resolved.get().value());
            return new SettingRead(stored.setting(), stored.warning());
        }
        NaruThinkingSetting modelDefault = modelDefaultSetting(task);
        return new SettingRead(modelDefault == null ? NaruThinkingSetting.DEFAULT : modelDefault, null);
    }

    private static NaruThinkingSetting.Stored parseSetting(NElement element) {
        if (element == null || element.isNull()) {
            return new NaruThinkingSetting.Stored(NaruThinkingSetting.DEFAULT, null);
        }
        if (element.isBoolean()) {
            return new NaruThinkingSetting.Stored(
                    Boolean.TRUE.equals(element.asBooleanValue().orNull())
                            ? NaruThinkingSetting.AUTO : NaruThinkingSetting.OFF, null);
        }
        return NaruThinkingSetting.parseStored(NaruTaskConfig.toText(element));
    }

    public static NaruThinkingSetting setting(NaruSession session) {
        if (session == null) {
            return NaruThinkingSetting.DEFAULT;
        }
        NOptional<NElement> raw = session.getSessionEnv(NaruThinkingConfig.THINKING_KEY);
        if (raw == null || !raw.isPresent() || raw.orNull() == null || raw.orNull().isNull()) {
            return NaruThinkingSetting.DEFAULT;
        }
        return parseSetting(raw.orNull()).setting();
    }

    /** The registration default for the task's current model, or null when none. */
    public static NaruThinkingSetting modelDefaultSetting(NaruTask task) {
        NaruModelConfig model = task == null ? null : task.model();
        if (model == null || task.session() == null || task.session().registrations() == null) {
            return null;
        }
        NaruModelRegistration reg = task.session().registrations().get(model.provider());
        if (reg == null || !reg.thinkingDefault().isPresent()) {
            return null;
        }
        try {
            return NaruThinkingSetting.parseStored(reg.thinkingDefault().get()).setting();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The resolved decision for the task's current model. Persisted values are resolved leniently. */
    public static NaruThinkingResolution resolution(NaruTask task) {
        SettingRead read = readSetting(task);
        NaruThinkingTuning tuning = NaruThinkingTuning.from(task);
        NaruThinkingResolution r = NaruThinkingResolver.resolveStored(read.setting(), capability(task),
                NaruThinkingPolicy.from(task), tuning);
        return withNote(r, read.warning(), tuning.warnings());
    }

    public static NaruThinkingResolution resolution(NaruTask task, NaruModelConfig model) {
        SettingRead read = readSetting(task);
        NaruThinkingTuning tuning = NaruThinkingTuning.from(task);
        NaruThinkingResolution r = NaruThinkingResolver.resolveStored(read.setting(), capability(task, model),
                NaruThinkingPolicy.from(task), tuning);
        return withNote(r, read.warning(), tuning.warnings());
    }

    private static NaruThinkingResolution withNote(NaruThinkingResolution r, String note) {
        return withNote(r, note, java.util.List.of());
    }

    private static NaruThinkingResolution withNote(NaruThinkingResolution r, String note,
                                                  java.util.List<String> extraWarnings) {
        if ((note == null || note.isBlank())
                && (extraWarnings == null || extraWarnings.isEmpty())) {
            return r;
        }
        java.util.List<String> warnings = new java.util.ArrayList<>(r.warnings());
        if (note != null && !note.isBlank()) {
            warnings.add(note);
        }
        if (extraWarnings != null) {
            for (String w : extraWarnings) {
                if (w != null && !w.isBlank() && !warnings.contains(w)) {
                    warnings.add(w);
                }
            }
        }
        return new NaruThinkingResolution(r.setting(), r.capability(), r.policy(), r.request(),
                warnings, r.error(), r.notes());
    }

    /** The stored source: task/session scope, {@code model default}, or {@code none}. */
    public static String source(NaruTask task) {
        if (task == null) {
            return "none";
        }
        NOptional<NaruTaskConfig.Resolved> resolved = NaruTaskConfig.resolve(task, NaruThinkingConfig.THINKING_KEY);
        if (resolved != null && resolved.isPresent()) {
            return resolved.get().scope();
        }
        return modelDefaultSetting(task) == null ? "none" : "model default";
    }

    /**
     * Sets the task override.
     *
     * <p>Strict policy refuses a setting that cannot be honoured and leaves the
     * stored value alone. Lenient policy stores it and records the adjustments.
     * Both return the resolution so the caller can show it.
     */
    public static NaruThinkingResolution set(NaruTask task, NaruThinkingSetting setting) {
        if (task == null) {
            return NaruThinkingResolver.resolve(setting, NaruThinkingCapability.none(), NaruThinkingPolicy.LENIENT);
        }
        NaruThinkingSetting next = setting == null ? NaruThinkingSetting.DEFAULT : setting;
        NaruThinkingSetting old = setting(task);
        NaruThinkingTuning tuning = NaruThinkingTuning.from(task);
        NaruThinkingResolution resolution = NaruThinkingResolver.resolve(next, capability(task),
                NaruThinkingPolicy.from(task), tuning);
        resolution = withNote(resolution, null, tuning.warnings());
        if (resolution.hasError()) {
            return resolution;
        }
        if (old.equals(next) && sameStored(task, next)) {
            return resolution;
        }
        if (next.isDefault()) {
            task.unsetTaskEnv(NaruThinkingConfig.THINKING_KEY);
        } else {
            task.setTaskEnv(NaruThinkingConfig.THINKING_KEY, NElement.ofString(next.format()));
        }
        publish(task, old, next, "task", resolution);
        announceWarnings(task, resolution);
        return resolution;
    }

    private static boolean sameStored(NaruTask task, NaruThinkingSetting setting) {
        NOptional<NElement> raw = task.getTaskEnv(NaruThinkingConfig.THINKING_KEY, false);
        if (setting.isDefault()) {
            return raw == null || !raw.isPresent();
        }
        return raw != null && raw.isPresent() && raw.orNull() != null
                && setting.format().equalsIgnoreCase(NaruTaskConfig.toText(raw.orNull()));
    }

    /**
     * Sets the session default. Validation against a particular model happens
     * when a task resolves it; the directive validates against the current task
     * first, because that is the model the user is looking at.
     */
    public static NaruThinkingResolution setSession(NaruSession session, NaruThinkingSetting setting) {
        if (session == null) {
            return NaruThinkingResolver.resolve(setting, NaruThinkingCapability.none(),
                    NaruThinkingPolicy.LENIENT);
        }
        NaruThinkingSetting next = setting == null ? NaruThinkingSetting.DEFAULT : setting;
        NaruThinkingSetting old = setting(session);
        NaruThinkingCapability capability = sessionCapability(session);
        NaruThinkingResolution resolution = capability == null
                ? new NaruThinkingResolution(next,
                NaruThinkingCapability.none(), NaruThinkingPolicy.LENIENT,
                NaruThinkingRequest.nothing(), null, null)
                : NaruThinkingResolver.resolve(next, capability, NaruThinkingPolicy.LENIENT);
        if (resolution.hasError()) {
            return resolution;
        }
        if (old.equals(next)) {
            return resolution;
        }
        if (next.isDefault()) {
            session.unsetSessionEnv(NaruThinkingConfig.THINKING_KEY);
        } else {
            session.setSessionEnv(NaruThinkingConfig.THINKING_KEY, NElement.ofString(next.format()));
        }
        // A session-level change has no task source; every task UI re-reads its
        // own setting and effective resolution when it sees this event.
        Map<String, NElement> payload = new LinkedHashMap<>();
        payload.put("taskId", NElement.of(-1L));
        payload.put("old", NElement.of(old.format()));
        payload.put("new", NElement.of(next.format()));
        payload.put("source", NElement.of("session"));
        payload.put("scope", NElement.of("session"));
        session.fireEvent(NaruEvent.THINKING_CHANGED, payload);
        return resolution;
    }

    /**
     * A session has no model of its own; validation uses the first task that has
     * one. With no task, the session default is stored without model-specific
     * validation and resolved when a task appears.
     */
    public static NaruThinkingCapability sessionCapability(NaruSession session) {
        if (session == null || session.tasks() == null) {
            return null;
        }
        for (NaruTask task : session.tasks()) {
            NaruModelConfig model = task.model();
            if (model != null) {
                return capability(task, model);
            }
        }
        return null;
    }

    /**
     * Called after a task's model changes. Publishes an event only when a
     * non-default setting exists, so the control can re-read the new model's
     * capability without polling. The actual warning is emitted on the next model
     * call, where the capability is known, once per distinct resolution.
     */
    public static void publishModelChanged(NaruTask task) {
        SettingRead read = task == null ? new SettingRead(NaruThinkingSetting.DEFAULT, null) : readSetting(task);
        if (read.setting().isDefault() && read.warning() == null) {
            return;
        }
        NaruModelConfig model = task.model();
        Lookup cached = lookup(task.session(), model, false);
        NaruThinkingTuning tuning = NaruThinkingTuning.from(task);
        if (cached.cached()) {
            NaruThinkingResolution resolution = withNote(NaruThinkingResolver.resolveStored(
                    read.setting(), cached.capability(), NaruThinkingPolicy.from(task), tuning),
                    read.warning(), tuning.warnings());
            publishModelResolution(task, resolution, "model-changed");
            announceWarnings(task, resolution);
            return;
        }

        // No capability yet. Tell the UI the setting is being re-evaluated now,
        // then probe off the caller's thread and publish the real resolution.
        Map<String, NElement> payload = new LinkedHashMap<>();
        payload.put("taskId", NElement.of(task.id()));
        payload.put("old", NElement.of(read.setting().format()));
        payload.put("new", NElement.of(read.setting().format()));
        payload.put("source", NElement.of("model"));
        payload.put("scope", NElement.of("task"));
        payload.put("reason", NElement.of("model-changed"));
        payload.put("pending", NElement.of(true));
        task.fireEvent(NaruEvent.THINKING_CHANGED, payload,
                NaruEventTargets.ofEveryone(), NaruRetentionPolicies.ofDefault());

        final NaruSession session = task.session();
        final NaruModelConfig probeModel = model;
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                Lookup probed = lookup(session, probeModel, true);
                // Even a probe that found no control is a result: publish the
                // fallback resolution so the user sees why the old setting no
                // longer applies. An exception above is the only silent case.
                SettingRead currentRead = readSetting(task);
                if (currentRead.setting().isDefault()) {
                    return;
                }
                NaruThinkingResolution resolution = withNote(NaruThinkingResolver.resolveStored(
                        currentRead.setting(), probed.capability(), NaruThinkingPolicy.from(task),
                        NaruThinkingTuning.from(task)),
                        currentRead.warning(), NaruThinkingTuning.from(task).warnings());
                publishModelResolution(task, resolution, "model-changed-probed");
                announceWarnings(task, resolution);
            } catch (RuntimeException ignored) {
                // a stopped session or a provider that cannot answer leaves the
                // lightweight event as the last word; no warning is invented
            }
        });
    }

    private static void publishModelResolution(NaruTask task, NaruThinkingResolution resolution,
                                               String reason) {
        Map<String, NElement> payload = new LinkedHashMap<>();
        payload.put("taskId", NElement.of(task.id()));
        payload.put("old", NElement.of(resolution.setting().format()));
        payload.put("new", NElement.of(resolution.setting().format()));
        payload.put("source", NElement.of(source(task)));
        payload.put("scope", NElement.of("task"));
        payload.put("reason", NElement.of(reason));
        payload.put("effective", NElement.of(resolution.request().format()));
        payload.put("thinking", NElement.of(resolution.request().thinkingFormat()));
        payload.put("depth", NElement.of(resolution.request().depthFormat()));
        payload.put("thinkingExactness", NElement.of(resolution.request().thinkingExactness().name()));
        payload.put("depthExactness", NElement.of(resolution.request().depthExactness().name()));
        payload.put("capability", NElement.of(resolution.capability().thinkingKind().name()));
        payload.put("reasoning", NElement.of(resolution.capability().reasoning().name()));
        payload.put("thinksByDefault", NElement.of(resolution.capability().thinksByDefault()));
        NArrayElementBuilder warnings = NArrayElementBuilder.of();
        for (String warning : resolution.warnings()) {
            warnings.add(warning);
        }
        payload.put("warnings", warnings.build());
        if (resolution.error() != null) {
            payload.put("error", NElement.of(resolution.error()));
        }
        task.fireEvent(NaruEvent.THINKING_CHANGED, payload,
                NaruEventTargets.ofEveryone(), NaruRetentionPolicies.ofDefault());
    }

    private static void publish(NaruTask task, NaruThinkingSetting old, NaruThinkingSetting next,
                                String source, NaruThinkingResolution resolution) {
        Map<String, NElement> payload = new LinkedHashMap<>();
        payload.put("taskId", NElement.of(task.id()));
        payload.put("old", NElement.of(old.format()));
        payload.put("new", NElement.of(next.format()));
        payload.put("source", NElement.of(source));
        payload.put("scope", NElement.of("task"));
        payload.put("effective", NElement.of(resolution.request().format()));
        payload.put("thinking", NElement.of(resolution.request().thinkingFormat()));
        payload.put("depth", NElement.of(resolution.request().depthFormat()));
        payload.put("thinkingExactness", NElement.of(resolution.request().thinkingExactness().name()));
        payload.put("depthExactness", NElement.of(resolution.request().depthExactness().name()));
        payload.put("capability", NElement.of(resolution.capability().thinkingKind().name()));
        payload.put("reasoning", NElement.of(resolution.capability().reasoning().name()));
        payload.put("thinksByDefault", NElement.of(resolution.capability().thinksByDefault()));
        NArrayElementBuilder warnings = NArrayElementBuilder.of();
        for (String warning : resolution.warnings()) {
            warnings.add(warning);
        }
        payload.put("warnings", warnings.build());
        if (resolution.error() != null) {
            payload.put("error", NElement.of(resolution.error()));
        }
        task.fireEvent(NaruEvent.THINKING_CHANGED, payload,
                NaruEventTargets.ofEveryone(), NaruRetentionPolicies.ofDefault());
    }

    private static void announceWarnings(NaruTask task, NaruThinkingResolution resolution) {
        if (resolution.warnings().isEmpty()) {
            return;
        }
        String key = task.id() + ":" + resolution.signature();
        if (LAST_WARNING_SIGNATURE.put(key, key) != null) {
            return;
        }
        for (String warning : resolution.warnings()) {
            task.addHistory(NaruMessage.engine(NMsg.ofC("thinking: %s", warning).asWarning()));
        }
    }

    /**
     * Reports request-time warnings once per distinct resolution. Called by the
     * protocol base, where the actual capability is known even when the setting
     * came from a session or a config file.
     */
    public static void announceOnce(NaruModelContext context, NaruThinkingResolution resolution) {
        if (context == null || resolution == null || resolution.warnings().isEmpty()) {
            return;
        }
        String key = context.sessionId() + ":" + context.taskId() + ":" + resolution.signature();
        if (LAST_WARNING_SIGNATURE.put(key, key) != null) {
            return;
        }
        for (String warning : resolution.warnings()) {
            context.notice(NMsg.ofC("thinking: %s", warning).asWarning());
        }
    }
}
