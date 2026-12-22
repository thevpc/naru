package net.thevpc.naru.api.model;

import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.util.NBlankable;
import net.thevpc.nuts.util.NIllegalArgumentException;
import net.thevpc.nuts.util.NStringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Adapter-level description of one model's thinking controls.
 *
 * <p>Two independent axes:
 *
 * <ul>
 *   <li><b>thinking</b>: {@code NONE}, {@code TOGGLE} or provider-owned
 *       {@code MODES} (Anthropic {@code adaptive}/{@code between_tools});</li>
 *   <li><b>depth</b>: {@code NONE}, a {@code LADDER} of opaque names, or a
 *       {@code BUDGET}.</li>
 * </ul>
 *
 * <p>This type is consumed by the resolver, adapters and UI. It is never the
 * user's setting vocabulary; that is {@link NaruThinkingSetting}.
 *
 * <p>A wire field may fuse the axes (Ollama {@code think}, Mistral Small
 * {@code reasoning_effort}); the adapter composes them, not the capability.
 */
public final class NaruThinkingCapability {

    public enum Reasoning { NEVER, OPTIONAL, ALWAYS }

    public enum ThinkingKind { NONE, TOGGLE, MODES }

    public enum DepthKind { NONE, LADDER, BUDGET }

    /** Whether depth matters only while reasoning is on, or to the whole response. */
    public enum Scope { THINKING_ONLY, WHOLE_RESPONSE }

    public enum Exposure { NATIVE, INLINE_TAGS, SUMMARY, HIDDEN }

    private static final NaruThinkingCapability NEVER =
            new Builder().reasoning(Reasoning.NEVER).build();

    private final Reasoning reasoning;
    private final boolean thinksByDefault;
    private final boolean canDisable;
    private final ThinkingKind thinkingKind;
    private final List<String> modes;
    private final String defaultMode;
    private final DepthKind depthKind;
    private final List<String> levels;
    private final String defaultLevel;
    private final int minBudget;
    private final int maxBudget;
    private final int defaultBudget;
    private final boolean supportsDynamic;
    private final Scope depthScope;
    private final boolean noneIsOff;
    private final Exposure exposure;
    private final String wire;
    private final Map<NaruThinkingRank, String> rankMapping;

    private NaruThinkingCapability(Builder b) {
        this.reasoning = b.reasoning == null ? Reasoning.NEVER : b.reasoning;
        this.thinkingKind = b.thinkingKind == null ? ThinkingKind.NONE : b.thinkingKind;
        this.modes = Collections.unmodifiableList(new ArrayList<>(b.modes));
        this.defaultMode = clean(b.defaultMode);
        this.depthKind = b.depthKind == null ? DepthKind.NONE : b.depthKind;
        this.levels = Collections.unmodifiableList(new ArrayList<>(b.levels));
        this.defaultLevel = clean(b.defaultLevel);
        this.minBudget = b.minBudget;
        this.maxBudget = b.maxBudget;
        this.defaultBudget = b.defaultBudget;
        this.supportsDynamic = b.supportsDynamic;
        this.depthScope = b.depthScope == null ? Scope.THINKING_ONLY : b.depthScope;
        this.noneIsOff = b.noneIsOff;
        this.exposure = b.exposure == null ? Exposure.HIDDEN : b.exposure;
        this.wire = clean(b.wire);
        this.thinksByDefault = b.thinksByDefault != null ? b.thinksByDefault
                : reasoning != Reasoning.NEVER;
        this.canDisable = b.canDisable != null ? b.canDisable
                : (reasoning != Reasoning.ALWAYS);
        EnumMap<NaruThinkingRank, String> ranks = new EnumMap<>(NaruThinkingRank.class);
        ranks.putAll(b.rankMapping);
        this.rankMapping = Collections.unmodifiableMap(ranks);
        validate();
    }

    private void validate() {
        if (thinkingKind == ThinkingKind.MODES) {
            if (modes.isEmpty()) {
                throw new NIllegalArgumentException(NMsg.ofC("MODES thinking needs at least one mode"));
            }
            if (defaultMode != null && !modes.contains(defaultMode)) {
                throw new NIllegalArgumentException(NMsg.ofC(
                        "default thinking mode '%s' is not one of %s", defaultMode, modes));
            }
        }
        if (depthKind == DepthKind.LADDER) {
            if (levels.isEmpty()) {
                throw new NIllegalArgumentException(NMsg.ofC("a depth LADDER needs at least one level"));
            }
            for (String level : levels) {
                if (level.matches("[+-]?\\d+")) {
                    throw new NIllegalArgumentException(NMsg.ofC(
                            "depth level names are identifiers, not numbers: '%s'", level));
                }
            }
            if (defaultLevel != null && !levels.contains(defaultLevel)) {
                throw new NIllegalArgumentException(NMsg.ofC(
                        "default depth level '%s' is not one of %s", defaultLevel, levels));
            }
        }
        if (depthKind == DepthKind.BUDGET && (minBudget < 0 || maxBudget < minBudget)) {
            throw new NIllegalArgumentException(NMsg.ofC(
                    "invalid thinking budget range [%d,%d]", minBudget, maxBudget));
        }
    }

    private static String clean(String s) {
        return NBlankable.isBlank(s) ? null : s.trim();
    }

    public static NaruThinkingCapability none() {
        return NEVER;
    }

    public static NaruThinkingCapability none(Reasoning reasoning, boolean thinksByDefault, Exposure exposure) {
        return new Builder().reasoning(reasoning).thinksByDefault(thinksByDefault)
                .exposure(exposure).build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public Reasoning reasoning() {
        return reasoning;
    }

    public boolean thinksByDefault() {
        return thinksByDefault;
    }

    public boolean canDisable() {
        return canDisable;
    }

    public ThinkingKind thinkingKind() {
        return thinkingKind;
    }

    public List<String> modes() {
        return modes;
    }

    public String defaultMode() {
        return defaultMode;
    }

    public DepthKind depthKind() {
        return depthKind;
    }

    public List<String> levels() {
        return levels;
    }

    public String defaultLevel() {
        return defaultLevel;
    }

    public int minBudget() {
        return minBudget;
    }

    public int maxBudget() {
        return maxBudget;
    }

    public int defaultBudget() {
        return defaultBudget;
    }

    public boolean supportsDynamic() {
        return supportsDynamic;
    }

    public Scope depthScope() {
        return depthScope;
    }

    public boolean noneIsOff() {
        return noneIsOff;
    }

    public Exposure exposure() {
        return exposure;
    }

    public String wire() {
        return wire;
    }

    public Map<NaruThinkingRank, String> rankMapping() {
        return rankMapping;
    }

    /** Whether the model can reason at all. Single source of truth for isThinking(). */
    public boolean isThinking() {
        return reasoning != Reasoning.NEVER;
    }

    public String defaultLabel() {
        return "default (" + (thinksByDefault ? "on" : "off") + ")";
    }

    public List<String> nativeValues(NaruThinkingSetting.NativeKind kind) {
        List<String> out = new ArrayList<>();
        if (kind == NaruThinkingSetting.NativeKind.MODE || kind == NaruThinkingSetting.NativeKind.ANY) {
            out.addAll(modes);
        }
        if (kind == NaruThinkingSetting.NativeKind.EFFORT || kind == NaruThinkingSetting.NativeKind.ANY) {
            out.addAll(levels);
        }
        return out;
    }

    public NaruThinkingCapability withWire(String wire) {
        Builder b = toBuilder();
        b.wire = wire;
        return b.build();
    }

    public Builder toBuilder() {
        Builder b = new Builder();
        b.reasoning = reasoning;
        b.thinksByDefault = thinksByDefault;
        b.canDisable = canDisable;
        b.thinkingKind = thinkingKind;
        b.modes = new ArrayList<>(modes);
        b.defaultMode = defaultMode;
        b.depthKind = depthKind;
        b.levels = new ArrayList<>(levels);
        b.defaultLevel = defaultLevel;
        b.minBudget = minBudget;
        b.maxBudget = maxBudget;
        b.defaultBudget = defaultBudget;
        b.supportsDynamic = supportsDynamic;
        b.depthScope = depthScope;
        b.noneIsOff = noneIsOff;
        b.exposure = exposure;
        b.wire = wire;
        b.rankMapping.putAll(rankMapping);
        return b;
    }

    /** Parses the registration declaration. */
    public static NaruThinkingCapability parse(String text) {
        if (NBlankable.isBlank(text)) {
            return none();
        }
        String[] clauses = text.trim().split(";");
        String primary = clauses[0].trim();
        Builder b = new Builder();
        boolean reasoningSet = false;
        boolean disableSet = false;
        parsePrimary(b, primary);
        for (int i = 1; i < clauses.length; i++) {
            String clause = clauses[i].trim();
            if (clause.isEmpty()) {
                continue;
            }
            int eq = clause.indexOf('=');
            String key = (eq < 0 ? clause : clause.substring(0, eq)).trim().toLowerCase(Locale.ROOT);
            String value = eq < 0 ? null : clause.substring(eq + 1).trim();
            switch (key) {
                case "reasoning":
                    b.reasoning = parseReasoning(value);
                    reasoningSet = true;
                    break;
                case "can-disable":
                    b.canDisable = true;
                    disableSet = true;
                    break;
                case "cannot-disable":
                case "nodisable":
                    b.canDisable = false;
                    disableSet = true;
                    break;
                case "thinks-by-default":
                    b.thinksByDefault = value == null || Boolean.parseBoolean(value);
                    break;
                case "default-on":
                    b.thinksByDefault = true;
                    break;
                case "default-off":
                    b.thinksByDefault = false;
                    break;
                case "scope":
                    b.depthScope = value != null && value.equalsIgnoreCase("whole")
                            ? Scope.WHOLE_RESPONSE : Scope.THINKING_ONLY;
                    break;
                case "none-is-off":
                    b.noneIsOff = value == null || Boolean.parseBoolean(value);
                    break;
                case "wire":
                    b.wire = value;
                    break;
                case "exposure":
                    try {
                        b.exposure = Exposure.valueOf(value == null ? "HIDDEN" : value.toUpperCase(Locale.ROOT));
                    } catch (IllegalArgumentException e) {
                        throw new NIllegalArgumentException(NMsg.ofC("unknown exposure '%s'", value));
                    }
                    break;
                case "depth":
                    parseDepth(b, value);
                    break;
                case "map":
                    parseRankMap(b, value);
                    break;
                default:
                    throw new NIllegalArgumentException(NMsg.ofC(
                            "unknown thinking capability modifier '%s'", clause));
            }
        }
        if (!reasoningSet) {
            b.reasoning = b.canDisable != null && !b.canDisable
                    ? Reasoning.ALWAYS
                    : (b.thinkingKind == ThinkingKind.NONE && b.depthKind == DepthKind.NONE
                    ? Reasoning.NEVER : Reasoning.OPTIONAL);
        }
        if (!disableSet && !reasoningSet && b.reasoning == Reasoning.ALWAYS) {
            b.canDisable = false;
        }
        return b.build();
    }

    private static void parsePrimary(Builder b, String primary) {
        String lower = primary.toLowerCase(Locale.ROOT);
        if (lower.equals("none")) {
            return;
        }
        if (lower.equals("toggle")) {
            b.thinkingKind = ThinkingKind.TOGGLE;
            return;
        }
        if (lower.startsWith("modes:")) {
            List<String> args = colonArgs(primary.substring("modes:".length()));
            b.thinkingKind = ThinkingKind.MODES;
            b.modes = csv(args.get(0));
            if (args.size() > 1) {
                b.defaultMode = args.get(1);
            }
            return;
        }
        if (lower.startsWith("ladder:")) {
            parseDepth(b, primary.substring("ladder:".length()), true);
            return;
        }
        if (lower.startsWith("budget:")) {
            parseDepth(b, primary.substring("budget:".length()), false);
            return;
        }
        throw new NIllegalArgumentException(NMsg.ofC(
                "unknown thinking capability '%s' (expected none, toggle, modes:..., ladder:..., budget:...)", primary));
    }

    private static void parseDepth(Builder b, String text) {
        if (text == null) {
            return;
        }
        String t = text.trim();
        String lower = t.toLowerCase(Locale.ROOT);
        if (lower.equals("none")) {
            b.depthKind = DepthKind.NONE;
            return;
        }
        if (lower.startsWith("ladder:")) {
            parseDepth(b, t.substring("ladder:".length()), true);
            return;
        }
        if (lower.startsWith("budget:")) {
            parseDepth(b, t.substring("budget:".length()), false);
            return;
        }
        if (t.startsWith("dynamic") || t.contains("-")) {
            parseDepth(b, t, false);
            return;
        }
        parseDepth(b, t, true);
    }

    private static void parseDepth(Builder b, String body, boolean ladder) {
        List<String> args = colonArgs(body);
        if (ladder) {
            b.depthKind = DepthKind.LADDER;
            b.levels = csv(args.get(0));
            if (args.size() > 1) {
                b.defaultLevel = args.get(1);
            }
        } else {
            b.depthKind = DepthKind.BUDGET;
            String range = args.get(0);
            int dash = range.indexOf('-');
            if (dash <= 0) {
                throw new NIllegalArgumentException(NMsg.ofC(
                        "budget depth needs min-max, got '%s'", range));
            }
            try {
                b.minBudget = Integer.parseInt(range.substring(0, dash).trim());
                b.maxBudget = Integer.parseInt(range.substring(dash + 1).trim());
            } catch (NumberFormatException e) {
                throw new NIllegalArgumentException(NMsg.ofC(
                        "budget depth needs a numeric min-max, got '%s'", range));
            }
            b.defaultBudget = b.minBudget;
            for (int i = 1; i < args.size(); i++) {
                String a = args.get(i);
                if (a.equalsIgnoreCase("dynamic")) {
                    b.supportsDynamic = true;
                } else {
                    try {
                        b.defaultBudget = Integer.parseInt(a);
                    } catch (NumberFormatException e) {
                        throw new NIllegalArgumentException(NMsg.ofC(
                                "unknown budget depth modifier '%s'", a));
                    }
                }
            }
        }
    }

    private static void parseRankMap(Builder b, String value) {
        if (value == null) {
            return;
        }
        for (String part : value.split(",")) {
            String p = part.trim();
            int eq = p.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            NaruThinkingRank rank = NaruThinkingRank.parse(p.substring(0, eq));
            String nativeValue = p.substring(eq + 1).trim();
            if (rank != null && !nativeValue.isEmpty()) {
                b.rankMapping.put(rank, nativeValue);
            }
        }
    }

    private static Reasoning parseReasoning(String value) {
        String v = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        switch (v) {
            case "never":
                return Reasoning.NEVER;
            case "optional":
                return Reasoning.OPTIONAL;
            case "always":
                return Reasoning.ALWAYS;
            default:
                throw new NIllegalArgumentException(NMsg.ofC(
                        "unknown reasoning '%s' (expected never, optional or always)", value));
        }
    }

    private static List<String> colonArgs(String value) {
        List<String> out = new ArrayList<>();
        for (String p : value.split(":")) {
            out.add(p.trim());
        }
        return out;
    }

    private static List<String> csv(String value) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String p : value.split(",")) {
            String s = p.trim();
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return new ArrayList<>(out);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        if (thinkingKind == ThinkingKind.MODES) {
            sb.append("modes:").append(String.join(",", modes));
            if (defaultMode != null) {
                sb.append(':').append(defaultMode);
            }
        } else if (thinkingKind == ThinkingKind.TOGGLE) {
            sb.append("toggle");
        } else if (depthKind == DepthKind.NONE) {
            sb.append("none");
        }
        if (depthKind != DepthKind.NONE) {
            if (sb.length() > 0) {
                sb.append(';');
            }
            if (depthKind == DepthKind.LADDER) {
                sb.append("depth=ladder:").append(String.join(",", levels));
                if (defaultLevel != null) {
                    sb.append(':').append(defaultLevel);
                }
            } else {
                sb.append("depth=budget:").append(minBudget).append('-').append(maxBudget);
                if (defaultBudget != minBudget) {
                    sb.append(':').append(defaultBudget);
                }
                if (supportsDynamic) {
                    sb.append(":dynamic");
                }
            }
        }
        if (reasoning != Reasoning.NEVER) {
            sb.append(";reasoning=").append(reasoning.name().toLowerCase(Locale.ROOT));
        }
        boolean derivedCanDisable = reasoning != Reasoning.ALWAYS;
        if (canDisable != derivedCanDisable) {
            sb.append(canDisable ? ";can-disable" : ";cannot-disable");
        }
        if (thinksByDefault != (reasoning != Reasoning.NEVER)) {
            sb.append(thinksByDefault ? ";thinks-by-default" : ";thinks-by-default=false");
        }
        if (depthScope == Scope.WHOLE_RESPONSE) {
            sb.append(";scope=whole");
        }
        if (noneIsOff) {
            sb.append(";none-is-off");
        }
        if (exposure != Exposure.HIDDEN) {
            sb.append(";exposure=").append(exposure.name().toLowerCase(Locale.ROOT));
        }
        if (wire != null) {
            sb.append(";wire=").append(wire);
        }
        if (!rankMapping.isEmpty()) {
            sb.append(";map=");
            boolean first = true;
            for (Map.Entry<NaruThinkingRank, String> e : rankMapping.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append(e.getKey().wireName()).append('=').append(e.getValue());
            }
        }
        return sb.toString();
    }

    @Override
    public boolean equals(Object o) {
        if (o == null || getClass() != o.getClass()) return false;
        NaruThinkingCapability that = (NaruThinkingCapability) o;
        return thinksByDefault == that.thinksByDefault && canDisable == that.canDisable
                && minBudget == that.minBudget && maxBudget == that.maxBudget
                && defaultBudget == that.defaultBudget && supportsDynamic == that.supportsDynamic
                && noneIsOff == that.noneIsOff && reasoning == that.reasoning
                && thinkingKind == that.thinkingKind && depthKind == that.depthKind
                && depthScope == that.depthScope && exposure == that.exposure
                && modes.equals(that.modes) && Objects.equals(defaultMode, that.defaultMode)
                && levels.equals(that.levels) && Objects.equals(defaultLevel, that.defaultLevel)
                && Objects.equals(wire, that.wire) && rankMapping.equals(that.rankMapping);
    }

    @Override
    public int hashCode() {
        return Objects.hash(reasoning, thinksByDefault, canDisable, thinkingKind, modes,
                defaultMode, depthKind, levels, defaultLevel, minBudget, maxBudget,
                defaultBudget, supportsDynamic, depthScope, noneIsOff, exposure, wire, rankMapping);
    }

    public static final class Builder {
        private Reasoning reasoning;
        private Boolean thinksByDefault;
        private Boolean canDisable;
        private ThinkingKind thinkingKind = ThinkingKind.NONE;
        private List<String> modes = new ArrayList<>();
        private String defaultMode;
        private DepthKind depthKind = DepthKind.NONE;
        private List<String> levels = new ArrayList<>();
        private String defaultLevel;
        private int minBudget;
        private int maxBudget;
        private int defaultBudget;
        private boolean supportsDynamic;
        private Scope depthScope = Scope.THINKING_ONLY;
        private boolean noneIsOff;
        private Exposure exposure = Exposure.HIDDEN;
        private String wire;
        private final Map<NaruThinkingRank, String> rankMapping = new LinkedHashMap<>();

        public Builder reasoning(Reasoning v) {
            this.reasoning = v;
            return this;
        }

        public Builder thinksByDefault(boolean v) {
            this.thinksByDefault = v;
            return this;
        }

        public Builder canDisable(boolean v) {
            this.canDisable = v;
            return this;
        }

        public Builder thinking(ThinkingKind kind) {
            this.thinkingKind = kind;
            return this;
        }

        public Builder modes(String defaultMode, String... modes) {
            this.thinkingKind = ThinkingKind.MODES;
            this.modes = new ArrayList<>(List.of(modes));
            this.defaultMode = defaultMode;
            return this;
        }

        public Builder ladder(String defaultLevel, String... levels) {
            this.depthKind = DepthKind.LADDER;
            this.levels = new ArrayList<>(List.of(levels));
            this.defaultLevel = defaultLevel;
            return this;
        }

        public Builder budget(int min, int max, int def, boolean dynamic) {
            this.depthKind = DepthKind.BUDGET;
            this.minBudget = min;
            this.maxBudget = max;
            this.defaultBudget = def;
            this.supportsDynamic = dynamic;
            return this;
        }

        public Builder depthScope(Scope v) {
            this.depthScope = v;
            return this;
        }

        public Builder noneIsOff(boolean v) {
            this.noneIsOff = v;
            return this;
        }

        public Builder exposure(Exposure v) {
            this.exposure = v;
            return this;
        }

        public Builder wire(String v) {
            this.wire = v;
            return this;
        }

        public Builder rank(NaruThinkingRank rank, String nativeValue) {
            this.rankMapping.put(rank, nativeValue);
            return this;
        }

        public NaruThinkingCapability build() {
            return new NaruThinkingCapability(this);
        }
    }
}
