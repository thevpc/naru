package net.thevpc.naru.api.model;

import net.thevpc.nuts.util.NBlankable;

/**
 * The five NARU-owned ordinal thinking ranks.
 *
 * <p>They are labels for ranks 1..5, not a provider vocabulary. A provider
 * ladder may use the same words, but that is a coincidence the resolver handles
 * as an exact-name match; it is never the definition of the rank.
 */
public enum NaruThinkingRank {

    MINIMAL(0),
    LOW(1),
    MEDIUM(2),
    HIGH(3),
    MAX(4);

    private final int index;

    NaruThinkingRank(int index) {
        this.index = index;
    }

    /** Zero-based position from minimal (0) to max (4). */
    public int index() {
        return index;
    }

    public String wireName() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    public static NaruThinkingRank parse(String text) {
        if (NBlankable.isBlank(text)) {
            return null;
        }
        String s = text.trim();
        for (NaruThinkingRank r : values()) {
            if (r.name().equalsIgnoreCase(s)) {
                return r;
            }
        }
        return null;
    }

    @Override
    public String toString() {
        return wireName();
    }
}
