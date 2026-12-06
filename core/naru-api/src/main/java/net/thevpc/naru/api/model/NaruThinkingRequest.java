package net.thevpc.naru.api.model;

import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.util.NIllegalArgumentException;

import java.util.Objects;

/**
 * The resolved, wire-neutral request: one value for the thinking axis and one
 * for the depth axis, each tagged with how exact it is.
 *
 * <p>Adapters compose fused provider fields from these two values; the resolver
 * never sees a provider field.
 */
public final class NaruThinkingRequest {

    public enum ThinkingType { NONE_SENT, DISABLED, ENABLED, MODE }

    public enum DepthType { NONE_SENT, LEVEL, BUDGET }

    private static final NaruThinkingRequest NOTHING =
            new NaruThinkingRequest(ThinkingType.NONE_SENT, null, DepthType.NONE_SENT,
                    null, 0, NaruThinkingExactness.EXACT, NaruThinkingExactness.EXACT);

    private final ThinkingType thinkingType;
    private final String mode;
    private final DepthType depthType;
    private final String level;
    private final int budget;
    private final NaruThinkingExactness thinkingExactness;
    private final NaruThinkingExactness depthExactness;

    public NaruThinkingRequest(ThinkingType thinkingType, String mode,
                               DepthType depthType, String level, int budget,
                               NaruThinkingExactness thinkingExactness,
                               NaruThinkingExactness depthExactness) {
        this.thinkingType = thinkingType == null ? ThinkingType.NONE_SENT : thinkingType;
        this.mode = mode;
        this.depthType = depthType == null ? DepthType.NONE_SENT : depthType;
        this.level = level;
        this.budget = budget;
        this.thinkingExactness = thinkingExactness == null ? NaruThinkingExactness.EXACT : thinkingExactness;
        this.depthExactness = depthExactness == null ? NaruThinkingExactness.EXACT : depthExactness;
        if (this.thinkingType == ThinkingType.MODE && (mode == null || mode.isBlank())) {
            throw new NIllegalArgumentException(NMsg.ofC("a MODE thinking request needs a mode name"));
        }
        if (this.depthType == DepthType.LEVEL && (level == null || level.isBlank())) {
            throw new NIllegalArgumentException(NMsg.ofC("a LEVEL depth request needs a level name"));
        }
        if (this.depthType == DepthType.BUDGET && budget < -1) {
            throw new NIllegalArgumentException(NMsg.ofC("invalid depth budget %d", budget));
        }
    }

    public static NaruThinkingRequest nothing() {
        return NOTHING;
    }

    public static NaruThinkingRequest compose(ThinkingType thinkingType, String mode,
                                              DepthType depthType, String level, int budget,
                                              NaruThinkingExactness thinkingExactness,
                                              NaruThinkingExactness depthExactness) {
        return new NaruThinkingRequest(thinkingType, mode, depthType, level, budget,
                thinkingExactness, depthExactness);
    }

    public ThinkingType thinkingType() {
        return thinkingType;
    }

    public String mode() {
        return mode;
    }

    public DepthType depthType() {
        return depthType;
    }

    public String level() {
        return level;
    }

    public int budget() {
        return budget;
    }

    public boolean isDynamicBudget() {
        return depthType == DepthType.BUDGET && budget == -1;
    }

    public NaruThinkingExactness thinkingExactness() {
        return thinkingExactness;
    }

    public NaruThinkingExactness depthExactness() {
        return depthExactness;
    }

    /** True when both axes are exact. */
    public boolean isExact() {
        return thinkingExactness == NaruThinkingExactness.EXACT
                && depthExactness == NaruThinkingExactness.EXACT;
    }

    public String format() {
        return "thinking=" + thinkingFormat() + " (" + thinkingExactness.name().toLowerCase() + ")"
                + ", depth=" + depthFormat() + " (" + depthExactness.name().toLowerCase() + ")";
    }

    public String thinkingFormat() {
        switch (thinkingType) {
            case DISABLED:
                return "off";
            case ENABLED:
                return "on";
            case MODE:
                return "mode:" + mode;
            case NONE_SENT:
            default:
                return "nothing";
        }
    }

    public String depthFormat() {
        switch (depthType) {
            case LEVEL:
                return level;
            case BUDGET:
                return budget < 0 ? "dynamic" : String.valueOf(budget);
            case NONE_SENT:
            default:
                return "nothing";
        }
    }

    @Override
    public String toString() {
        return format();
    }

    @Override
    public boolean equals(Object o) {
        if (o == null || getClass() != o.getClass()) return false;
        NaruThinkingRequest that = (NaruThinkingRequest) o;
        return budget == that.budget && thinkingType == that.thinkingType
                && depthType == that.depthType && Objects.equals(mode, that.mode)
                && Objects.equals(level, that.level)
                && thinkingExactness == that.thinkingExactness
                && depthExactness == that.depthExactness;
    }

    @Override
    public int hashCode() {
        return Objects.hash(thinkingType, mode, depthType, level, budget,
                thinkingExactness, depthExactness);
    }
}
