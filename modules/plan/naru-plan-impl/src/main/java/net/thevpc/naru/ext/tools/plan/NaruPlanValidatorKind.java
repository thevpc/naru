package net.thevpc.naru.ext.tools.plan;

import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.util.NOptional;

/**
 * The gate that must pass before an item's work is accepted as {@link
 * NaruPlanItemStatus#DONE}.
 *
 * <p>The kind is part of the plan graph; the dispatcher ({@code NaruPlanExecutor})
 * runs the corresponding validator task and records its verdict through the
 * manager, so a plan can be reloaded and audited without re-running the gate.
 */
public enum NaruPlanValidatorKind {
    /**
     * No gate. The executor's own completion report is accepted as-is.
     */
    NONE,
    /**
     * A separate review task asks a model to approve or reject the item's output.
     */
    MODEL_REVIEW,
    /**
     * A human approves the item before it is accepted. Implemented with a task
     * parked on the session's input channel via the {@code /input} statement, so it
     * works for background plan items without requiring them to be foreground.
     */
    USER_APPROVAL;

    public boolean isGate() {
        return this != NONE;
    }

    public static NOptional<NaruPlanValidatorKind> parse(String s) {
        if (s == null || s.isBlank()) {
            return NOptional.of(NaruPlanValidatorKind.NONE);
        }
        try {
            return NOptional.of(NaruPlanValidatorKind.valueOf(s.trim().toUpperCase().replace('-', '_')));
        } catch (IllegalArgumentException e) {
            return NOptional.ofNamedError(NMsg.ofC("invalid plan validator '%s'", s));
        }
    }
}
