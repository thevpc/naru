package net.thevpc.naru.api.model;

import net.thevpc.naru.api.model.NaruThinkingCapability.DepthKind;
import net.thevpc.naru.api.model.NaruThinkingCapability.Exposure;
import net.thevpc.naru.api.model.NaruThinkingCapability.Reasoning;
import net.thevpc.naru.api.model.NaruThinkingCapability.Scope;
import net.thevpc.naru.api.model.NaruThinkingCapability.ThinkingKind;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.util.NBlankable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Provider/model preset table.
 *
 * <p>Each row maps a provider type and model glob to an adapter-level
 * capability and a wire-adapter id. Provider code only selects the adapter.
 * A user file may add or replace rows without a release:
 *
 * <pre>
 * {
 *   presets: [
 *     { provider: "ollama", model: "my-model*",
 *       capability: "toggle;depth=ladder:low,medium,high:medium",
 *       wire: "ollama-native", asOf: "2026-12-04" }
 *   ]
 * }
 * </pre>
 *
 * Files are read from the project/user {@code .naru/local/config} and
 * {@code .naru/config} areas. Later matching rows win; explicit registration
 * declarations always win.
 */
public final class NaruThinkingPresets {

    public record Match(NaruThinkingCapability capability, String wire, String asOf) {
    }

    /** One broken row or unreadable user preset file: never fatal, always reportable. */
    public record Problem(String path, int row, String message) {
        public Problem {
            path = path == null ? "?" : path;
            message = message == null || message.isBlank() ? "invalid preset" : message;
        }

        /** Human-readable one-line form naming the file and, when known, the 1-based row. */
        public String describe() {
            return path + (row > 0 ? " row " + row : "") + ": " + message;
        }

        @Override
        public String toString() {
            return describe();
        }
    }

    private record Preset(String provider, Pattern model, NaruThinkingCapability capability,
                          String wire, String asOf) {
        boolean matches(String type, String modelName) {
            return glob(provider, type) && model.matcher(modelName == null ? "" : modelName).matches();
        }
    }

    private static final String AS_OF = "2026-12-06";
    private static final List<Preset> BUILT_INS = builtIns();
    private static final AtomicLong USER_LOADED_AT = new AtomicLong();
    private static volatile List<Preset> userPresets = List.of();
    private static volatile List<Problem> userProblems = List.of();

    private NaruThinkingPresets() {
    }

    public static Match forModel(String providerType, String model) {
        String type = providerType == null ? "" : providerType.toLowerCase(Locale.ROOT);
        String m = model == null ? "" : model;
        List<Preset> all = new ArrayList<>(BUILT_INS);
        all.addAll(userPresets());
        for (int i = all.size() - 1; i >= 0; i--) {
            Preset p = all.get(i);
            if (p.matches(type, m)) {
                return new Match(p.capability(), p.wire(), p.asOf());
            }
        }
        return null;
    }

    public static List<Match> builtInMatches() {
        List<Match> out = new ArrayList<>();
        for (Preset p : BUILT_INS) {
            out.add(new Match(p.capability(), p.wire(), p.asOf()));
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * Problems found while reading the user preset files: unreadable files and invalid rows.
     * A bad row is skipped (built-ins and valid rows still answer) and reported here with its
     * path and 1-based row number; nothing in this class ever throws because of user data.
     */
    public static List<Problem> problems() {
        // reading the table refreshes the problem list with the same 5s cadence as the presets
        userPresets();
        return userProblems;
    }

    /** Drop the cached user preset table and read the files again (e.g. after editing them). */
    public static void reloadUserPresets() {
        reloadUserPresetsForTests();
    }

    static void reloadUserPresetsForTests() {
        USER_LOADED_AT.set(0);
        userPresets = loadUserPresets();
    }

    private static List<Preset> userPresets() {
        long now = System.currentTimeMillis();
        long last = USER_LOADED_AT.get();
        if (now - last > 5000 && USER_LOADED_AT.compareAndSet(last, now)) {
            userPresets = loadUserPresets();
        }
        return userPresets;
    }

    private static List<Preset> loadUserPresets() {
        List<Preset> out = new ArrayList<>();
        List<Problem> problems = new ArrayList<>();
        for (NPath path : List.of(
                NPath.ofUserHome().resolve(".naru/local/config/thinking-presets.tson"),
                NPath.ofUserHome().resolve(".naru/config/thinking-presets.tson"),
                NPath.of(System.getProperty("user.dir", ".")).resolve(".naru/local/config/thinking-presets.tson"),
                NPath.of(System.getProperty("user.dir", ".")).resolve(".naru/config/thinking-presets.tson"))) {
            if (path == null || !path.isRegularFile()) {
                continue;
            }
            String pathText = path.toString();
            try {
                NElement root = NElementReader.ofTson().read(path);
                NElement presets = root;
                if (root.isAnyObject()) {
                    presets = root.asObject().get().get("presets").orNull();
                }
                if (presets == null || !presets.isArray()) {
                    problems.add(new Problem(pathText, 0, "expected a presets array"));
                    continue;
                }
                int row = 0;
                for (NElement e : presets.asArray().get()) {
                    row++;
                    NObjectElement o = e.asObject().orNull();
                    if (o == null) {
                        problems.add(new Problem(pathText, row, "preset row is not an object"));
                        continue;
                    }
                    String provider = o.getStringValue("provider").orElse("*");
                    String model = o.getStringValue("model").orElse("*");
                    String capability = o.getStringValue("capability").orNull();
                    if (NBlankable.isBlank(capability)) {
                        capability = o.getStringValue("thinking").orNull();
                    }
                    if (NBlankable.isBlank(capability)) {
                        problems.add(new Problem(pathText, row, "missing capability (or thinking)"));
                        continue;
                    }
                    NaruThinkingCapability parsed;
                    try {
                        parsed = NaruThinkingCapability.parse(capability);
                    } catch (RuntimeException ex) {
                        problems.add(new Problem(pathText, row, "invalid capability '" + capability
                                + "': " + String.valueOf(ex.getMessage())));
                        continue;
                    }
                    String asOf = o.getStringValue("asOf").orNull();
                    if (asOf != null && !asOf.isBlank()) {
                        try {
                            java.time.LocalDate.parse(asOf.trim());
                        } catch (RuntimeException ex) {
                            problems.add(new Problem(pathText, row, "invalid asOf '" + asOf
                                    + "' (expected YYYY-MM-DD); row kept without a date"));
                            asOf = null;
                        }
                    }
                    out.add(new Preset(provider, globPattern(model), parsed,
                            o.getStringValue("wire").orNull(), asOf));
                }
            } catch (RuntimeException ex) {
                problems.add(new Problem(pathText, 0, "cannot read presets: "
                        + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage())));
            }
        }
        userProblems = problems.isEmpty() ? List.of() : Collections.unmodifiableList(problems);
        return Collections.unmodifiableList(out);
    }

    private static boolean glob(String pattern, String value) {
        return globPattern(pattern).matcher(value == null ? "" : value).matches();
    }

    private static Pattern globPattern(String pattern) {
        String p = pattern == null || pattern.isBlank() ? "*" : pattern;
        StringBuilder regex = new StringBuilder("^");
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c == '*') {
                regex.append(".*");
            } else if (c == '?') {
                regex.append('.');
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        regex.append('$');
        return Pattern.compile(regex.toString());
    }

    private static List<Preset> builtIns() {
        List<Preset> p = new ArrayList<>();

        // ── OpenAI: effort is the depth axis ───────────────────────────────────
        add(p, "openai", "gpt-6*", ladder(Reasoning.OPTIONAL, true, false,
                List.of("low", "medium", "high", "xhigh", "max"), "high", Exposure.HIDDEN), "openai");
        add(p, "openai", "gpt-5.6*", ladder(Reasoning.OPTIONAL, true, true,
                List.of("none", "low", "medium", "high", "xhigh", "max"), "medium", Exposure.HIDDEN), "openai");
        add(p, "openai", "gpt-5*", ladder(Reasoning.OPTIONAL, true, false,
                List.of("minimal", "low", "medium", "high"), "medium", Exposure.HIDDEN), "openai");
        add(p, "openai", "o1*", ladder(Reasoning.OPTIONAL, true, false,
                List.of("low", "medium", "high"), "medium", Exposure.HIDDEN), "openai");
        add(p, "openai", "o3*", ladder(Reasoning.OPTIONAL, true, false,
                List.of("low", "medium", "high"), "medium", Exposure.HIDDEN), "openai");
        add(p, "openai", "o4*", ladder(Reasoning.OPTIONAL, true, false,
                List.of("low", "medium", "high"), "medium", Exposure.HIDDEN), "openai");

        // ── OpenRouter (normalised reasoning object) ───────────────────────────
        add(p, "openrouter", "openai/*", ladder(Reasoning.OPTIONAL, true, true,
                List.of("none", "minimal", "low", "medium", "high"), "medium", Exposure.NATIVE), "openrouter");
        add(p, "openrouter", "anthropic/*", ladder(Reasoning.OPTIONAL, true, true,
                List.of("low", "medium", "high", "max"), "high", Exposure.NATIVE), "openrouter");
        add(p, "openrouter", "google/*", ladder(Reasoning.OPTIONAL, true, true,
                List.of("minimal", "low", "medium", "high"), "high", Exposure.NATIVE), "openrouter");
        add(p, "openrouter", "deepseek/*", ladder(Reasoning.OPTIONAL, true, true,
                List.of("low", "high", "max"), "high", Exposure.NATIVE), "openrouter");
        add(p, "openrouter", "x-ai/*", ladder(Reasoning.OPTIONAL, true, false,
                List.of("low", "medium", "high", "xhigh"), "high", Exposure.NATIVE), "openrouter");
        add(p, "openrouter", "qwen/*", toggle(Reasoning.OPTIONAL, true, true, Exposure.NATIVE), "openrouter");
        add(p, "openrouter", "moonshotai/*", toggle(Reasoning.OPTIONAL, true, true, Exposure.NATIVE), "openrouter");

        // ── Groq ───────────────────────────────────────────────────────────────
        add(p, "groq", "openai/gpt-oss*", ladder(Reasoning.ALWAYS, true, false,
                List.of("low", "medium", "high"), "medium", Exposure.NATIVE), "openai");
        add(p, "groq", "gpt-oss*", ladder(Reasoning.ALWAYS, true, false,
                List.of("low", "medium", "high"), "medium", Exposure.NATIVE), "openai");
        add(p, "groq", "qwen/*", ladder(Reasoning.OPTIONAL, true, true,
                List.of("none", "low", "medium", "high"), "medium", Exposure.NATIVE), "openai");
        add(p, "groq", "meta-models/muse*", ladder(Reasoning.ALWAYS, true, false,
                List.of("low", "medium", "high", "xhigh"), "xhigh", Exposure.NATIVE), "openai");

        // ── Cerebras ───────────────────────────────────────────────────────────
        add(p, "cerebras", "*", ladder(Reasoning.ALWAYS, true, false,
                List.of("low", "medium", "high", "max"), "medium", Exposure.NATIVE), "openai");
        add(p, "cerebras", "gpt-oss*", ladder(Reasoning.ALWAYS, true, false,
                List.of("low", "medium", "high"), "medium", Exposure.NATIVE), "openai");
        add(p, "cerebras", "qwen*", ladder(Reasoning.OPTIONAL, true, true,
                List.of("none", "low", "medium", "high"), "medium", Exposure.NATIVE), "openai");
        add(p, "cerebras", "gemma*", ladder(Reasoning.OPTIONAL, true, true,
                List.of("none", "low", "medium", "high"), "none", Exposure.NATIVE), "openai");

        // ── Gemini native ──────────────────────────────────────────────────────
        add(p, "gemini", "gemini-2.5*", budget(Reasoning.OPTIONAL, true, true,
                0, 24576, 0, true, Exposure.SUMMARY), "gemini-budget");
        add(p, "gemini", "gemini-3-pro*", ladder(Reasoning.ALWAYS, true, false,
                List.of("low", "high"), "high", Exposure.SUMMARY), "gemini-level");
        add(p, "gemini", "gemini-3*", ladder(Reasoning.ALWAYS, true, false,
                List.of("minimal", "low", "medium", "high"), "high", Exposure.SUMMARY), "gemini-level");
        add(p, "gemini", "gemini-3.8*", ladder(Reasoning.ALWAYS, true, false,
                List.of("low", "medium", "high"), "high", Exposure.SUMMARY), "gemini-level");
        add(p, "gemini", "gemini-4*", ladder(Reasoning.ALWAYS, true, false,
                List.of("low", "medium", "high", "xhigh"), "high", Exposure.SUMMARY), "gemini-level");

        // ── Ollama native ──────────────────────────────────────────────────────
        add(p, "ollama", "gpt-oss*", both(Reasoning.OPTIONAL, true, true,
                List.of("low", "medium", "high"), "medium", Exposure.NATIVE), "ollama-native");
        add(p, "ollama", "qwen3*", toggle(Reasoning.OPTIONAL, true, true, Exposure.NATIVE), "ollama-native");
        add(p, "ollama", "deepseek-r1*", toggle(Reasoning.OPTIONAL, true, true, Exposure.NATIVE), "ollama-native");

        // ── Qwen / DashScope ───────────────────────────────────────────────────
        add(p, "qwen", "qwen3*", toggle(Reasoning.OPTIONAL, true, true, Exposure.NATIVE), "qwen");
        add(p, "qwen", "qwen-turbo*", toggle(Reasoning.OPTIONAL, true, true, Exposure.NATIVE), "qwen");
        add(p, "qwen", "qwen-plus*", toggle(Reasoning.OPTIONAL, true, true, Exposure.NATIVE), "qwen");
        add(p, "qwen", "qwen-max*", toggle(Reasoning.OPTIONAL, true, true, Exposure.NATIVE), "qwen");

        // ── DeepSeek ───────────────────────────────────────────────────────────
        add(p, "deepseek", "*", both(Reasoning.OPTIONAL, true, true,
                List.of("low", "high", "max"), "high", Exposure.NATIVE), "deepseek");
        add(p, "deepseek", "deepseek-reasoner*", none(Reasoning.ALWAYS, true, Exposure.NATIVE), "none");
        add(p, "deepseek", "deepseek-flash*", both(Reasoning.OPTIONAL, true, true,
                List.of("low", "high", "max"), "high", Exposure.NATIVE), "deepseek");
        add(p, "deepseek", "deepseek-v4-pro*", both(Reasoning.OPTIONAL, true, true,
                List.of("low", "high", "max"), "high", Exposure.NATIVE), "deepseek");

        // ── xAI / Grok ─────────────────────────────────────────────────────────
        add(p, "xai", "grok-4.7*", ladder(Reasoning.ALWAYS, true, false,
                List.of("low", "medium", "high", "xhigh"), "high", Exposure.NATIVE), "xai");
        add(p, "xai", "grok-4.6*", ladder(Reasoning.ALWAYS, true, false,
                List.of("low", "medium", "high", "xhigh"), "high", Exposure.NATIVE), "xai");
        add(p, "xai", "grok-4.5*", ladder(Reasoning.ALWAYS, true, false,
                List.of("low", "medium", "high"), "high", Exposure.NATIVE), "xai");
        add(p, "xai", "grok-4.3*", ladder(Reasoning.OPTIONAL, true, true,
                List.of("none", "low", "medium"), "low", Exposure.NATIVE), "xai");
        add(p, "xai", "grok-4.20-multi-agent*", none(Reasoning.NEVER, false, Exposure.NATIVE), "none");

        // ── Mistral ────────────────────────────────────────────────────────────
        add(p, "mistral", "mistral-large-4*", ladder(Reasoning.ALWAYS, true, false,
                List.of("low", "medium", "high"), "high", Exposure.NATIVE), "openai");
        add(p, "mistral", "mistral-medium-3-5*", both(Reasoning.OPTIONAL, true, true,
                List.of("none", "high"), "none", Exposure.NATIVE), "openai");
        // Live /v1/models on 2026-12-25 lists both mistral-medium-3-5 and the dotted
        // alias mistral-medium-3.5; keep the alias additive so existing rows stay stable.
        add(p, "mistral", "mistral-medium-3.5*", both(Reasoning.OPTIONAL, true, true,
                List.of("none", "high"), "none", Exposure.NATIVE), "openai");
        add(p, "mistral", "mistral-small-2603*", both(Reasoning.OPTIONAL, true, true,
                List.of("none", "high"), "none", Exposure.NATIVE), "openai");
        add(p, "mistral", "zai-glm-5-3*", ladder(Reasoning.ALWAYS, true, false,
                List.of("low", "high", "max"), "low", Exposure.NATIVE), "openai");

        // ── Kimi / Moonshot ────────────────────────────────────────────────────
        add(p, "kimi", "kimi-k2*", toggle(Reasoning.OPTIONAL, true, true, Exposure.NATIVE), "kimi");
        add(p, "kimi", "kimi-k2.6*", toggle(Reasoning.OPTIONAL, true, true, Exposure.NATIVE), "kimi");
        add(p, "kimi", "kimi-k2.5*", toggle(Reasoning.OPTIONAL, true, true, Exposure.NATIVE), "kimi");
        add(p, "kimi", "kimi-k2-thinking*", none(Reasoning.ALWAYS, true, Exposure.NATIVE), "none");
        add(p, "kimi", "kimi-k2.7-code*", none(Reasoning.ALWAYS, true, Exposure.NATIVE), "none");
        add(p, "kimi", "kimi-k3*", ladder(Reasoning.ALWAYS, true, false,
                List.of("low", "high", "max"), "max", Exposure.NATIVE), "openai");
        add(p, "kimi", "kimi-k3.2*", ladder(Reasoning.ALWAYS, true, false,
                List.of("low", "medium", "high", "xhigh", "max"), "max", Exposure.NATIVE), "openai");

        // ── NVIDIA NIM ─────────────────────────────────────────────────────────
        add(p, "nvidia", "deepseek-ai/deepseek-v4-flash*", ladder(Reasoning.OPTIONAL, true, true,
                List.of("none", "high", "max"), "high", Exposure.NATIVE), "openai");
        add(p, "nvidia", "deepseek-ai/deepseek-v4-pro*", toggle(Reasoning.OPTIONAL, true, true, Exposure.NATIVE),
                "chat-template-thinking");
        add(p, "nvidia", "moonshotai/kimi*", toggle(Reasoning.OPTIONAL, true, true, Exposure.NATIVE),
                "chat-template-thinking");
        add(p, "nvidia", "qwen/*", toggle(Reasoning.OPTIONAL, true, true, Exposure.NATIVE),
                "chat-template-enable-thinking");
        add(p, "nvidia", "openai/gpt-oss*", ladder(Reasoning.ALWAYS, true, false,
                List.of("low", "medium", "high"), "medium", Exposure.NATIVE), "chat-template-thinking");

        // ── Anthropic ──────────────────────────────────────────────────────────
        add(p, "anthropic", "*", bothBudget(Reasoning.OPTIONAL, false, true,
                1024, 32768, 8192, Exposure.SUMMARY), "anthropic-budget");
        add(p, "anthropic", "claude-sonnet-5*", modes(Reasoning.ALWAYS, true, true,
                List.of("adaptive", "between_tools"), "adaptive",
                List.of("low", "medium", "high", "xhigh", "max"), "high",
                Scope.WHOLE_RESPONSE, Exposure.SUMMARY), "anthropic-effort");
        add(p, "anthropic", "claude-opus-5-5*", modes(Reasoning.ALWAYS, true, false,
                List.of("adaptive"), "adaptive", List.of("low", "medium", "high", "xhigh", "max"), "medium",
                Scope.WHOLE_RESPONSE, Exposure.SUMMARY), "anthropic-effort");
        add(p, "anthropic", "claude-fable*", modes(Reasoning.ALWAYS, true, false,
                List.of("adaptive"), "adaptive", List.of("low", "medium", "high", "xhigh", "max"), "high",
                Scope.WHOLE_RESPONSE, Exposure.SUMMARY), "anthropic-effort");
        add(p, "anthropic", "claude-mythos*", modes(Reasoning.ALWAYS, true, false,
                List.of("adaptive"), "adaptive", List.of("low", "medium", "high", "xhigh", "max"), "high",
                Scope.WHOLE_RESPONSE, Exposure.SUMMARY), "anthropic-effort");
        add(p, "anthropic", "claude-sonnet-5-5*", modes(Reasoning.ALWAYS, true, true,
                List.of("adaptive", "between_tools"), "adaptive",
                List.of("low", "medium", "high", "xhigh", "max"), "high",
                Scope.WHOLE_RESPONSE, Exposure.SUMMARY), "anthropic-between-tools");
        add(p, "anthropic", "claude-sonnet-5.5*", modes(Reasoning.ALWAYS, true, true,
                List.of("adaptive", "between_tools"), "adaptive",
                List.of("low", "medium", "high", "xhigh", "max"), "high",
                Scope.WHOLE_RESPONSE, Exposure.SUMMARY), "anthropic-between-tools");
        add(p, "anthropic", "claude-haiku-5*", modes(Reasoning.ALWAYS, true, true,
                List.of("adaptive", "between_tools"), "adaptive",
                List.of("low", "medium", "high", "xhigh", "max"), "medium",
                Scope.WHOLE_RESPONSE, Exposure.SUMMARY), "anthropic-effort");
        add(p, "anthropic", "claude-opus-5*", modes(Reasoning.ALWAYS, true, true,
                List.of("adaptive"), "adaptive",
                List.of("low", "medium", "high", "xhigh", "max"), "high",
                Scope.WHOLE_RESPONSE, Exposure.SUMMARY), "anthropic-effort");
        add(p, "anthropic", "claude-opus-4-8*", modes(Reasoning.OPTIONAL, false, true,
                List.of("adaptive"), "adaptive",
                List.of("low", "medium", "high", "xhigh", "max"), "high",
                Scope.WHOLE_RESPONSE, Exposure.SUMMARY), "anthropic-effort");
        add(p, "anthropic", "claude-opus-4-7*", modes(Reasoning.OPTIONAL, false, true,
                List.of("adaptive"), "adaptive",
                List.of("low", "medium", "high", "xhigh", "max"), "high",
                Scope.WHOLE_RESPONSE, Exposure.SUMMARY), "anthropic-effort");
        add(p, "anthropic", "claude-opus-4-6*", modes(Reasoning.OPTIONAL, false, true,
                List.of("adaptive"), "adaptive",
                List.of("low", "medium", "high", "max"), "high",
                Scope.WHOLE_RESPONSE, Exposure.SUMMARY), "anthropic-effort");
        add(p, "anthropic", "claude-sonnet-4-6*", modes(Reasoning.OPTIONAL, false, true,
                List.of("adaptive"), "adaptive",
                List.of("low", "medium", "high", "max"), "high",
                Scope.WHOLE_RESPONSE, Exposure.SUMMARY), "anthropic-effort");

        // ── llama.cpp / local ──────────────────────────────────────────────────
        add(p, "llamacpp", "*", toggle(Reasoning.OPTIONAL, false, true, Exposure.NATIVE),
                "chat-template-enable-thinking");
        add(p, "colibri", "*", none(Reasoning.NEVER, false, Exposure.NATIVE), "none");

        // ── GitHub Models: retired 2026-07-30 ──────────────────────────────────
        add(p, "github", "*", none(Reasoning.NEVER, false, Exposure.NATIVE), "none");

        // ── Generic custom ─────────────────────────────────────────────────────
        add(p, "custom", "*", none(Reasoning.NEVER, false, Exposure.NATIVE), "none");
        return Collections.unmodifiableList(p);
    }

    private static void add(List<Preset> list, String provider, String model,
                            NaruThinkingCapability capability, String wire) {
        list.add(new Preset(provider, globPattern(model), capability, wire, AS_OF));
    }

    private static NaruThinkingCapability none(Reasoning reasoning, boolean thinksByDefault,
                                               Exposure exposure) {
        return NaruThinkingCapability.builder()
                .reasoning(reasoning).thinksByDefault(thinksByDefault).exposure(exposure).build();
    }

    private static NaruThinkingCapability toggle(Reasoning reasoning, boolean thinksByDefault,
                                                 boolean canDisable, Exposure exposure) {
        return NaruThinkingCapability.builder()
                .reasoning(reasoning).thinksByDefault(thinksByDefault).canDisable(canDisable)
                .thinking(ThinkingKind.TOGGLE).exposure(exposure).build();
    }

    private static NaruThinkingCapability ladder(Reasoning reasoning, boolean thinksByDefault,
                                                 boolean canDisable, List<String> levels,
                                                 String def, Exposure exposure) {
        return NaruThinkingCapability.builder()
                .reasoning(reasoning).thinksByDefault(thinksByDefault).canDisable(canDisable)
                .depthScope(Scope.THINKING_ONLY)
                .ladder(def, levels.toArray(new String[0]))
                .exposure(exposure).build();
    }

    /** Thinking toggle plus a fused depth ladder (Ollama gpt-oss, DeepSeek, Mistral Small 4). */
    private static NaruThinkingCapability both(Reasoning reasoning, boolean thinksByDefault,
                                               boolean canDisable, List<String> levels,
                                               String def, Exposure exposure) {
        return NaruThinkingCapability.builder()
                .reasoning(reasoning).thinksByDefault(thinksByDefault).canDisable(canDisable)
                .thinking(ThinkingKind.TOGGLE)
                .depthScope(Scope.THINKING_ONLY)
                .ladder(def, levels.toArray(new String[0]))
                .noneIsOff(levels.stream().anyMatch(x -> x.equalsIgnoreCase("none")))
                .exposure(exposure).build();
    }

    private static NaruThinkingCapability budget(Reasoning reasoning, boolean thinksByDefault,
                                                 boolean canDisable, int min, int max, int def,
                                                 boolean dynamic, Exposure exposure) {
        return NaruThinkingCapability.builder()
                .reasoning(reasoning).thinksByDefault(thinksByDefault).canDisable(canDisable)
                .depthScope(Scope.THINKING_ONLY)
                .budget(min, max, def, dynamic)
                .exposure(exposure).build();
    }

    private static NaruThinkingCapability bothBudget(Reasoning reasoning, boolean thinksByDefault,
                                                     boolean canDisable, int min, int max, int def,
                                                     Exposure exposure) {
        return NaruThinkingCapability.builder()
                .reasoning(reasoning).thinksByDefault(thinksByDefault).canDisable(canDisable)
                .thinking(ThinkingKind.TOGGLE)
                .depthScope(Scope.THINKING_ONLY)
                .budget(min, max, def, false)
                .exposure(exposure).build();
    }

    private static NaruThinkingCapability modes(Reasoning reasoning, boolean thinksByDefault,
                                                boolean canDisable, List<String> modes,
                                                String defaultMode, List<String> levels,
                                                String defaultLevel, Scope scope,
                                                Exposure exposure) {
        return NaruThinkingCapability.builder()
                .reasoning(reasoning).thinksByDefault(thinksByDefault).canDisable(canDisable)
                .modes(defaultMode, modes.toArray(new String[0]))
                .depthScope(scope)
                .ladder(defaultLevel, levels.toArray(new String[0]))
                .exposure(exposure).build();
    }
}
