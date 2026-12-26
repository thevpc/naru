package net.thevpc.naru.api.store;

import net.thevpc.naru.api.model.NaruMessage;

import java.time.Instant;

/**
 * A message body together with its immutable store identity, creation sequence and
 * optional creation timestamp. {@code creationSequence} and {@code createdAt} are assigned
 * once when the message is first stored and never change when history order changes.
 */
public record NaruStoredMessage(String id, long creationSequence, NaruMessage message, Instant createdAt) {

    /** Backwards-compatible constructor for stores that do not record creation timestamps. */
    public NaruStoredMessage(String id, long creationSequence, NaruMessage message) {
        this(id, creationSequence, message, null);
    }
}
