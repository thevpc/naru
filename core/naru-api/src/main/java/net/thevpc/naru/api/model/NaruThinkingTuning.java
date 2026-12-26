package net.thevpc.naru.api.model;

import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.util.NBlankable;
import net.thevpc.nuts.util.NOptional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The default token values used when a level and a budget have to be translated
 * into each other.
 *
 * <p>Deliberately a small table rather than a formula hidden in the resolver:
 * providers do not agree on what a level means, and a team that has measured its
 * own model should be able to change the mapping without a code change. The
 * defaults are conservative and documented; they are not a claim about any one
 * provider's internal budget.
 *
 * <p>The canonical configuration key is {@code model.thinking.levelBudgets}
 * ({@code low:1024,medium:8192,high:16384}). A malformed entry is reported as a
 * warning and ignored while the rest of the table (and the defaults) still
 * apply; the key is deliberately not duplicated as {@code rankBudgets}.
 */
public final class NaruThinkingTuning {

    public static final String LEVEL_BUDGETS_KEY = "model.thinking.levelBudgets";

    private static final Map<String, Integer> DEFAULTS;

    static {
        Map<String, Integer> m = new LinkedHashMap<>();
        m.put("none", 0);
        m.put("off", 0);
        m.put("disabled", 0);
        m.put("minimal", 1024);
        m.put("low", 4096);
        m.put("medium", 8192);
        m.put("high", 16384);
        m.put("xhigh", 32768);
        m.put("max", 32768);
        DEFAULTS = Collections.unmodifiableMap(m);
    }

    private final Map<String, Integer> levelBudgets;
    private final List<String> warnings;

    private NaruThinkingTuning(Map<String, Integer> levelBudgets, List<String> warnings) {
        this.levelBudgets = Collections.unmodifiableMap(new LinkedHashMap<>(levelBudgets));
        this.warnings = Collections.unmodifiableList(new ArrayList<>(warnings));
    }

    public static NaruThinkingTuning defaults() {
        return new NaruThinkingTuning(DEFAULTS, List.of());
    }

    /** Reads the optional override table from the normal configuration chain. */
    public static NaruThinkingTuning from(NaruTask task) {
        NOptional<NElement> value = task == null ? null : NaruTaskConfig.find(task, LEVEL_BUDGETS_KEY);
        return value == null || !value.isPresent() || value.orNull() == null
                ? defaults() : parse(NaruTaskConfig.toText(value.orNull()));
    }

    public static NaruThinkingTuning from(NaruModelContext context) {
        NOptional<NElement> value = context == null ? null : context.config(LEVEL_BUDGETS_KEY);
        return value == null || !value.isPresent() || value.orNull() == null
                ? defaults() : parse(NaruTaskConfig.toText(value.orNull()));
    }

    /**
     * Parses {@code low:1024,medium:8192}. Malformed entries are ignored rather
     * than becoming zero, and each one is recorded in {@link #warnings()} so
     * {@code /thinking} can report the fallback instead of hiding it.
     */
    public static NaruThinkingTuning parse(String text) {
        if (NBlankable.isBlank(text)) {
            return defaults();
        }
        Map<String, Integer> m = new LinkedHashMap<>(DEFAULTS);
        List<String> warnings = new ArrayList<>();
        for (String raw : text.split(",", -1)) {
            String p = raw.trim();
            if (p.isEmpty()) {
                continue;
            }
            int colon = p.indexOf(':');
            if (colon <= 0 || colon == p.length() - 1) {
                warnings.add("model.thinking.levelBudgets ignored '" + p + "' (expected level:tokens)");
                continue;
            }
            String name = p.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String number = p.substring(colon + 1).trim();
            if (name.isEmpty()) {
                warnings.add("model.thinking.levelBudgets ignored '" + p + "' (missing level)");
                continue;
            }
            try {
                int tokens = Integer.parseInt(number);
                if (tokens < 0) {
                    warnings.add("model.thinking.levelBudgets ignored '" + p + "' (negative tokens)");
                    continue;
                }
                m.put(name, tokens);
            } catch (NumberFormatException e) {
                warnings.add("model.thinking.levelBudgets ignored '" + p + "' (not a number)");
            }
        }
        return new NaruThinkingTuning(m, warnings);
    }

    /** Problems found while reading the configured table; empty for the defaults. */
    public List<String> warnings() {
        return warnings;
    }

    /**
     * The budget a level means for this capability.
     *
     * <p>For a LEVELS capability, an unknown name is placed by its position in the
     * ordered list (lowest first), so a model that invents {@code thoughtful} still
     * gets a sane translation. For a BUDGET capability, an unknown name uses the
     * capability's default budget.
     */
    public int budgetForLevel(String level, NaruThinkingCapability capability) {
        if (level == null) {
            return capability == null ? 0 : capability.defaultBudget();
        }
        Integer known = levelBudgets.get(level.toLowerCase(Locale.ROOT));
        if (known != null) {
            return known;
        }
        if (capability != null && capability.depthKind() == NaruThinkingCapability.DepthKind.LADDER) {
            int index = capability.levels().indexOf(level);
            if (index < 0) {
                index = 0;
            }
            return ladder(index);
        }
        return capability == null ? 0 : capability.defaultBudget();
    }

    private static int ladder(int index) {
        int value = 1024;
        for (int i = 0; i < index && value < 65536; i++) {
            value *= 2;
        }
        return Math.min(value, 65536);
    }

    /**
     * The level nearest to a requested budget. Ties go to the lower level, which
     * is the cheaper and faster one.
     */
    public String levelForBudget(int tokens, NaruThinkingCapability capability) {
        if (capability == null || capability.depthKind() != NaruThinkingCapability.DepthKind.LADDER
                || capability.levels().isEmpty()) {
            return null;
        }
        List<String> levels = capability.levels();
        String best = levels.get(0);
        long bestDistance = Long.MAX_VALUE;
        for (String level : levels) {
            int candidate = budgetForLevel(level, capability);
            long distance = Math.abs((long) candidate - (long) tokens);
            if (distance < bestDistance) {
                best = level;
                bestDistance = distance;
            }
        }
        return best;
    }

    /** The NARU-wide budget for a portable rank, using this tuning table. */
    public int budgetForRank(NaruThinkingRank rank) {
        return rank == null ? 0 : budgetForLevel(rank.wireName(), null);
    }

    /** The first level that literally means "off", or null. */
    public static String offLevel(NaruThinkingCapability capability) {
        if (capability == null) {
            return null;
        }
        for (String level : capability.levels()) {
            String l = level.toLowerCase(Locale.ROOT);
            if (l.equals("off") || l.equals("none") || l.equals("disabled") || l.equals("disable")) {
                return level;
            }
        }
        return null;
    }
}
