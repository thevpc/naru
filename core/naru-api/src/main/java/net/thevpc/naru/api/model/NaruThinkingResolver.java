package net.thevpc.naru.api.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure resolution from a portable setting to the two adapter axes.
 *
 * <p>No I/O. Warnings, exactness and errors are all computed here so every
 * caller (directive, UI, API, routines, spawn) behaves identically.
 */
public final class NaruThinkingResolver {

    private NaruThinkingResolver() {
    }

    public static NaruThinkingResolution resolve(NaruThinkingSetting setting,
                                                 NaruThinkingCapability capability,
                                                 NaruThinkingPolicy policy) {
        return resolve(setting, capability, policy, NaruThinkingTuning.defaults(), false);
    }

    public static NaruThinkingResolution resolve(NaruThinkingSetting setting,
                                                 NaruThinkingCapability capability,
                                                 NaruThinkingPolicy policy,
                                                 NaruThinkingTuning tuning) {
        return resolve(setting, capability, policy, tuning, false);
    }

    /** Resolve a persisted value: an invalid native value warns and falls back instead of throwing. */
    public static NaruThinkingResolution resolveStored(NaruThinkingSetting setting,
                                                       NaruThinkingCapability capability,
                                                       NaruThinkingPolicy policy) {
        return resolve(setting, capability, policy, NaruThinkingTuning.defaults(), true);
    }

    public static NaruThinkingResolution resolveStored(NaruThinkingSetting setting,
                                                       NaruThinkingCapability capability,
                                                       NaruThinkingPolicy policy,
                                                       NaruThinkingTuning tuning) {
        return resolve(setting, capability, policy, tuning, true);
    }

    private static NaruThinkingResolution resolve(NaruThinkingSetting setting,
                                                  NaruThinkingCapability capability,
                                                  NaruThinkingPolicy policy,
                                                  NaruThinkingTuning tuning,
                                                  boolean stored) {
        NaruThinkingSetting s = setting == null ? NaruThinkingSetting.DEFAULT : setting;
        NaruThinkingCapability c = capability == null ? NaruThinkingCapability.none() : capability;
        NaruThinkingPolicy p = policy == null ? NaruThinkingPolicy.LENIENT : policy;
        NaruThinkingTuning t = tuning == null ? NaruThinkingTuning.defaults() : tuning;
        State st = new State(p, stored, s, c);

        if (s.isDefault()) {
            return st.resolution(NaruThinkingRequest.nothing());
        }

        if (s.isNative()) {
            return resolveNative(s, c, t, st);
        }

        NaruThinkingRequest.ThinkingType tt = NaruThinkingRequest.ThinkingType.NONE_SENT;
        String mode = null;
        NaruThinkingExactness tex = NaruThinkingExactness.EXACT;
        NaruThinkingRequest.DepthType dt = NaruThinkingRequest.DepthType.NONE_SENT;
        String level = null;
        int budget = 0;
        NaruThinkingExactness dex = NaruThinkingExactness.EXACT;

        if (s.isOff()) {
            if (c.thinkingKind() != NaruThinkingCapability.ThinkingKind.NONE && c.canDisable()) {
                tt = NaruThinkingRequest.ThinkingType.DISABLED;
                tex = NaruThinkingExactness.EXACT;
            } else if (c.thinkingKind() == NaruThinkingCapability.ThinkingKind.NONE) {
                DepthChoice off = offDepth(c, st);
                if (off != null) {
                    dt = off.type;
                    level = off.level;
                    budget = off.budget;
                    dex = off.exactness;
                } else if (c.canDisable()) {
                    tt = NaruThinkingRequest.ThinkingType.DISABLED;
                    tex = NaruThinkingExactness.EXACT;
                } else {
                    tex = NaruThinkingExactness.IGNORED;
                    st.issue(tex, "this model cannot be asked to stop thinking");
                }
            } else {
                // thinking can be controlled but cannot be disabled: use the
                // lowest depth if there is one, otherwise keep it on.
                DepthChoice lowest = lowestDepth(c);
                if (lowest != null) {
                    dt = lowest.type;
                    level = lowest.level;
                    budget = lowest.budget;
                    dex = NaruThinkingExactness.COERCED;
                    st.issue(dex, "'off' is not possible on this model; using its lowest depth");
                } else {
                    tt = c.thinkingKind() == NaruThinkingCapability.ThinkingKind.MODES
                            ? NaruThinkingRequest.ThinkingType.MODE
                            : NaruThinkingRequest.ThinkingType.ENABLED;
                    mode = c.defaultMode();
                    tex = NaruThinkingExactness.COERCED;
                    st.issue(tex, "'off' is not possible on this model; keeping thinking on");
                }
            }
        } else if (s.isAuto()) {
            if (c.thinkingKind() == NaruThinkingCapability.ThinkingKind.MODES
                    && (c.modes().stream().anyMatch(x -> x.equalsIgnoreCase("adaptive"))
                    || c.defaultMode() != null)) {
                tt = NaruThinkingRequest.ThinkingType.MODE;
                mode = c.modes().stream().filter(x -> x.equalsIgnoreCase("adaptive"))
                        .findFirst().orElse(c.defaultMode());
                tex = NaruThinkingExactness.EXACT;
            } else if (c.depthKind() == NaruThinkingCapability.DepthKind.BUDGET
                    && c.supportsDynamic()) {
                dt = NaruThinkingRequest.DepthType.BUDGET;
                budget = -1;
                dex = NaruThinkingExactness.EXACT;
            } else {
                st.note("this model has no 'auto' control; nothing is sent");
                tex = NaruThinkingExactness.IGNORED;
                dex = NaruThinkingExactness.IGNORED;
            }
        } else {
            // RANK or BUDGET: first gate/mode thinking, then depth.
            switch (c.thinkingKind()) {
                case TOGGLE:
                    tt = NaruThinkingRequest.ThinkingType.ENABLED;
                    if (c.depthKind() == NaruThinkingCapability.DepthKind.NONE
                            && (s.isBudget() || (s.isRank() && s.rank() != NaruThinkingRank.MINIMAL))) {
                        tex = NaruThinkingExactness.COERCED;
                        st.issue(tex, "this model only supports on/off; the requested depth becomes 'on'");
                    }
                    break;
                case MODES:
                    tt = NaruThinkingRequest.ThinkingType.MODE;
                    mode = c.defaultMode() != null ? c.defaultMode()
                            : (c.modes().isEmpty() ? null : c.modes().get(0));
                    tex = NaruThinkingExactness.EXACT;
                    break;
                case NONE:
                default:
                    tt = NaruThinkingRequest.ThinkingType.NONE_SENT;
                    tex = NaruThinkingExactness.EXACT;
                    break;
            }

            if (c.depthKind() == NaruThinkingCapability.DepthKind.NONE) {
                if (c.thinkingKind() == NaruThinkingCapability.ThinkingKind.NONE) {
                    dex = NaruThinkingExactness.IGNORED;
                    st.issue(dex, "this model exposes no thinking depth");
                }
            } else if (c.depthKind() == NaruThinkingCapability.DepthKind.LADDER) {
                if (s.isRank()) {
                    LevelChoice lc = mapRank(s.rank(), c);
                    level = lc.level;
                    dex = lc.exactness;
                    if (dex == NaruThinkingExactness.COERCED) {
                        st.issue(dex, lc.message);
                    }
                } else {
                    String nearest = t.levelForBudget(s.budget(), c);
                    level = nearest;
                    dex = NaruThinkingExactness.COERCED;
                    st.issue(dex, "this model selects levels, not token budgets; budget "
                            + s.budget() + " becomes level '" + nearest + "'");
                }
                dt = NaruThinkingRequest.DepthType.LEVEL;
            } else { // BUDGET depth
                int wanted = s.isRank() ? t.budgetForRank(s.rank()) : s.budget();
                int effective = Math.max(c.minBudget(), Math.min(c.maxBudget(), wanted));
                budget = effective;
                if (s.isRank()) {
                    dex = effective != wanted ? NaruThinkingExactness.COERCED
                            : NaruThinkingExactness.APPROXIMATE;
                    if (dex == NaruThinkingExactness.COERCED) {
                        st.issue(dex, "rank budget " + wanted + " was clamped to the model range ["
                                + c.minBudget() + "," + c.maxBudget() + "] as " + effective);
                    }
                } else if (effective != wanted) {
                    dex = NaruThinkingExactness.COERCED;
                    st.issue(dex, "budget " + wanted + " was clamped to the model range ["
                            + c.minBudget() + "," + c.maxBudget() + "] as " + effective);
                } else {
                    dex = NaruThinkingExactness.EXACT;
                }
                dt = NaruThinkingRequest.DepthType.BUDGET;
            }
        }

        NaruThinkingRequest request = NaruThinkingRequest.compose(tt, mode, dt, level, budget, tex, dex);
        return st.resolution(request);
    }

    private static NaruThinkingResolution resolveNative(NaruThinkingSetting s,
                                                        NaruThinkingCapability c,
                                                        NaruThinkingTuning t,
                                                        State st) {
        String value = s.nativeValue();
        String lower = value == null ? "" : value.toLowerCase(Locale.ROOT);
        NaruThinkingSetting.NativeKind kind = s.nativeKind();

        boolean asMode = kind == NaruThinkingSetting.NativeKind.MODE
                || (kind == NaruThinkingSetting.NativeKind.ANY
                && c.thinkingKind() == NaruThinkingCapability.ThinkingKind.MODES
                && c.modes().stream().anyMatch(x -> x.equalsIgnoreCase(value)));
        boolean asLevel = kind == NaruThinkingSetting.NativeKind.EFFORT
                || (kind == NaruThinkingSetting.NativeKind.ANY
                && c.depthKind() == NaruThinkingCapability.DepthKind.LADDER
                && c.levels().stream().anyMatch(x -> x.equalsIgnoreCase(value)));

        if (asMode) {
            if (c.thinkingKind() != NaruThinkingCapability.ThinkingKind.MODES
                    || c.modes().stream().noneMatch(x -> x.equalsIgnoreCase(value))) {
                return st.invalidNative("thinking mode", value, c.modes());
            }
            String mode = c.modes().stream().filter(x -> x.equalsIgnoreCase(value)).findFirst().orElse(value);
            return st.resolution(NaruThinkingRequest.compose(
                    NaruThinkingRequest.ThinkingType.MODE, mode,
                    NaruThinkingRequest.DepthType.NONE_SENT, null, 0,
                    NaruThinkingExactness.EXACT, NaruThinkingExactness.EXACT));
        }
        if (asLevel) {
            if (c.depthKind() != NaruThinkingCapability.DepthKind.LADDER) {
                return st.invalidNative("depth level", value, c.levels());
            }
            String level = c.levels().stream().filter(x -> x.equalsIgnoreCase(value)).findFirst().orElse(null);
            if (level == null) {
                return st.invalidNative("depth level", value, c.levels());
            }
            NaruThinkingRequest.ThinkingType tt = NaruThinkingRequest.ThinkingType.NONE_SENT;
            String mode = null;
            if (c.thinkingKind() == NaruThinkingCapability.ThinkingKind.TOGGLE) {
                tt = NaruThinkingRequest.ThinkingType.ENABLED;
            } else if (c.thinkingKind() == NaruThinkingCapability.ThinkingKind.MODES) {
                tt = NaruThinkingRequest.ThinkingType.MODE;
                mode = c.defaultMode();
            }
            return st.resolution(NaruThinkingRequest.compose(tt, mode,
                    NaruThinkingRequest.DepthType.LEVEL, level, 0,
                    NaruThinkingExactness.EXACT, NaruThinkingExactness.EXACT));
        }
        if (kind == NaruThinkingSetting.NativeKind.ANY
                && c.depthKind() == NaruThinkingCapability.DepthKind.BUDGET
                && lower.matches("\\d+")) {
            int wanted = Integer.parseInt(lower);
            int effective = Math.max(c.minBudget(), Math.min(c.maxBudget(), wanted));
            NaruThinkingExactness dex = effective == wanted
                    ? NaruThinkingExactness.EXACT : NaruThinkingExactness.COERCED;
            if (dex == NaruThinkingExactness.COERCED) {
                st.issue(dex, "native budget " + wanted + " was clamped to " + effective);
            }
            return st.resolution(NaruThinkingRequest.compose(
                    NaruThinkingRequest.ThinkingType.NONE_SENT, null,
                    NaruThinkingRequest.DepthType.BUDGET, null, effective,
                    NaruThinkingExactness.EXACT, dex));
        }
        List<String> allowed = new ArrayList<>();
        allowed.addAll(c.modes());
        allowed.addAll(c.levels());
        return st.invalidNative(kind == NaruThinkingSetting.NativeKind.MODE ? "thinking mode"
                : kind == NaruThinkingSetting.NativeKind.EFFORT ? "effort" : "native value",
                value, allowed);
    }

    private static LevelChoice mapRank(NaruThinkingRank rank, NaruThinkingCapability c) {
        String explicit = c.rankMapping().get(rank);
        if (explicit != null) {
            String match = c.levels().stream().filter(x -> x.equals(explicit)).findFirst().orElse(null);
            if (match != null) {
                return new LevelChoice(match, NaruThinkingExactness.EXACT, null);
            }
        }
        String own = c.levels().stream().filter(x -> x.equalsIgnoreCase(rank.wireName()))
                .findFirst().orElse(null);
        if (own != null) {
            return new LevelChoice(own, NaruThinkingExactness.EXACT, null);
        }
        int n = c.levels().size();
        int idx = n <= 1 ? 0 : roundHalfDown(rank.index() * (n - 1) / 4.0);
        String level = c.levels().get(Math.max(0, Math.min(n - 1, idx)));
        return new LevelChoice(level, NaruThinkingExactness.APPROXIMATE, null);
    }

    private static int roundHalfDown(double value) {
        int floor = (int) Math.floor(value);
        double fraction = value - floor;
        return fraction <= 0.5 ? floor : floor + 1;
    }

    private static DepthChoice lowestDepth(NaruThinkingCapability c) {
        switch (c.depthKind()) {
            case LADDER:
                return DepthChoice.level(c.levels().get(0), NaruThinkingExactness.COERCED);
            case BUDGET:
                return DepthChoice.budget(Math.max(0, c.minBudget()), NaruThinkingExactness.COERCED);
            default:
                return null;
        }
    }

    private static DepthChoice offDepth(NaruThinkingCapability c, State st) {
        switch (c.depthKind()) {
            case LADDER: {
                String off = NaruThinkingTuning.offLevel(c);
                if (off != null && (c.noneIsOff() || !"none".equalsIgnoreCase(off)
                        || c.noneIsOff())) {
                    return DepthChoice.level(off, NaruThinkingExactness.EXACT);
                }
                if (c.noneIsOff()) {
                    String none = c.levels().stream().filter(x -> x.equalsIgnoreCase("none"))
                            .findFirst().orElse(null);
                    if (none != null) {
                        return DepthChoice.level(none, NaruThinkingExactness.EXACT);
                    }
                }
                if (!c.canDisable()) {
                    st.issue(NaruThinkingExactness.COERCED,
                            "no level of this model means 'off'; using the lowest level");
                    return lowestDepth(c);
                }
                return null;
            }
            case BUDGET:
                if (c.minBudget() <= 0) {
                    return DepthChoice.budget(0, NaruThinkingExactness.EXACT);
                }
                if (!c.canDisable()) {
                    st.issue(NaruThinkingExactness.COERCED,
                            "the smallest budget is " + c.minBudget() + "; using it");
                    return DepthChoice.budget(c.minBudget(), NaruThinkingExactness.COERCED);
                }
                return null;
            default:
                return null;
        }
    }

    private static final class LevelChoice {
        final String level;
        final NaruThinkingExactness exactness;
        final String message;

        LevelChoice(String level, NaruThinkingExactness exactness, String message) {
            this.level = level;
            this.exactness = exactness;
            this.message = message;
        }
    }

    private static final class DepthChoice {
        final NaruThinkingRequest.DepthType type;
        final String level;
        final int budget;
        final NaruThinkingExactness exactness;

        DepthChoice(NaruThinkingRequest.DepthType type, String level, int budget,
                    NaruThinkingExactness exactness) {
            this.type = type;
            this.level = level;
            this.budget = budget;
            this.exactness = exactness;
        }

        static DepthChoice level(String level, NaruThinkingExactness e) {
            return new DepthChoice(NaruThinkingRequest.DepthType.LEVEL, level, 0, e);
        }

        static DepthChoice budget(int budget, NaruThinkingExactness e) {
            return new DepthChoice(NaruThinkingRequest.DepthType.BUDGET, null, budget, e);
        }
    }

    private static final class State {
        final NaruThinkingPolicy policy;
        final boolean stored;
        final NaruThinkingSetting setting;
        final NaruThinkingCapability capability;
        final List<String> warnings = new ArrayList<>();
        final List<String> notes = new ArrayList<>();
        String error;

        State(NaruThinkingPolicy policy, boolean stored, NaruThinkingSetting setting,
              NaruThinkingCapability capability) {
            this.policy = policy;
            this.stored = stored;
            this.setting = setting;
            this.capability = capability;
        }

        void issue(NaruThinkingExactness exactness, String message) {
            if (exactness == NaruThinkingExactness.EXACT
                    || exactness == NaruThinkingExactness.APPROXIMATE
                    || message == null) {
                return;
            }
            if (policy == NaruThinkingPolicy.STRICT) {
                if (error == null) {
                    error = message;
                }
            } else {
                warnings.add(message);
            }
        }

        void note(String message) {
            if (message != null) {
                notes.add(message);
            }
        }

        NaruThinkingResolution invalidNative(String axis, String value, List<String> allowed) {
            String message = axis + " '" + value + "' is not declared by this model"
                    + (allowed == null || allowed.isEmpty() ? "" : "; allowed: " + String.join(", ", allowed));
            if (stored) {
                notes.add(message + "; falling back to default");
                return new NaruThinkingResolution(setting, capability, policy,
                        NaruThinkingRequest.nothing(), warnings, null, notes);
            }
            return new NaruThinkingResolution(setting, capability, policy,
                    NaruThinkingRequest.nothing(), warnings, message, notes);
        }

        NaruThinkingResolution resolution(NaruThinkingRequest request) {
            return new NaruThinkingResolution(setting, capability, policy, request,
                    warnings, error, notes);
        }
    }

    public static String describe(NaruThinkingCapability capability) {
        if (capability == null) {
            return "none";
        }
        return capability.reasoning().name().toLowerCase(Locale.ROOT)
                + ", " + capability.defaultLabel()
                + ", thinking=" + capability.thinkingKind().name().toLowerCase(Locale.ROOT)
                + (capability.thinkingKind() == NaruThinkingCapability.ThinkingKind.MODES
                ? "(" + String.join(",", capability.modes()) + ")" : "")
                + ", depth=" + capability.depthKind().name().toLowerCase(Locale.ROOT)
                + (capability.depthKind() == NaruThinkingCapability.DepthKind.LADDER
                ? "(" + String.join(",", capability.levels()) + ")" : "")
                + (capability.depthKind() == NaruThinkingCapability.DepthKind.BUDGET
                ? "(" + capability.minBudget() + "-" + capability.maxBudget() + ")" : "")
                + ", scope=" + (capability.depthScope() == NaruThinkingCapability.Scope.WHOLE_RESPONSE
                ? "whole" : "thinking");
    }

    public static String allowedValues(NaruThinkingCapability capability) {
        if (capability == null) {
            return NaruThinkingSetting.validForms();
        }
        List<String> out = new ArrayList<>();
        out.add("default");
        out.add("off");
        out.add("auto");
        out.add("minimal");
        out.add("low");
        out.add("medium");
        out.add("high");
        out.add("max");
        out.add("budget:<tokens>");
        for (String v : capability.nativeValues(NaruThinkingSetting.NativeKind.MODE)) {
            out.add("native:mode=" + v);
        }
        for (String v : capability.nativeValues(NaruThinkingSetting.NativeKind.EFFORT)) {
            out.add("native:" + v);
        }
        return String.join(", ", out);
    }
}
