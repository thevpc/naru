package net.thevpc.naru.api.store;

import net.thevpc.naru.api.agent.NaruRole;

import java.time.Instant;
import java.util.Set;

/**
 * Keyset query over a task's history in position order. The cursor is opaque to callers
 * and points to an immutable message identity from a previous page; creation ordering
 * metadata ({@link NaruStoredMessage#creationSequence()}, {@link NaruStoredMessage#createdAt()})
 * stays attached to each message even when history positions are edited.
 */
public record NaruMessageQuery(String cursor, NaruMessageQueryDirection direction, int limit,
                               Set<NaruRole> roles, Instant createdFrom, Instant createdTo) {
    public NaruMessageQuery {
        direction = direction == null ? NaruMessageQueryDirection.FORWARD : direction;
        if (limit < 1) throw new IllegalArgumentException("limit must be positive");
        roles = roles == null ? Set.of() : Set.copyOf(roles);
    }

    public static NaruMessageQuery first(int limit) {
        return new NaruMessageQuery(null, NaruMessageQueryDirection.FORWARD, limit, Set.of(), null, null);
    }

    /** Inclusive lower bound check, matching creation-range filters. */
    public boolean acceptsInstant(Instant createdAt) {
        if (createdAt == null) {
            return true;
        }
        if (createdFrom != null && createdAt.isBefore(createdFrom)) {
            return false;
        }
        return createdTo == null || !createdAt.isAfter(createdTo);
    }
}
