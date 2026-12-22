package net.thevpc.naru.api.model;

/** How closely one resolved axis matches what the user asked for. */
public enum NaruThinkingExactness {
    /** The native value is exactly the requested value. */
    EXACT,
    /** A rank was rounded to the nearest native step; informational only. */
    APPROXIMATE,
    /** The shape or a constraint changed: budget to level, clamp, toggle, off coercion. */
    COERCED,
    /** Nothing could be sent for this axis. */
    IGNORED
}
