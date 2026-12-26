package net.thevpc.naru.api.scheduler;

import java.util.List;
import java.util.function.Predicate;

public interface NaruSessionEventLog {

    void append(NaruEvent event);

    List<NaruEvent> scan(long fromSeq, Predicate<NaruEvent> filter);

    void markConsumed(long seq, long tid);

    void drop(long seq);

    long currentSeq();

    NaruEvent get(long seq);

    /**
     * Observes future appended events. The listener is called on the thread that
     * appended the event, so a host showing the log must marshal to its own
     * display thread. A broken listener must not fail the append.
     */
    default void addListener(NaruEventLogListener listener) {
    }

    default void removeListener(NaruEventLogListener listener) {
    }

    /**
     * Events appended after {@code lastSeenSeq}, in sequence order. Passing
     * {@code 0} replays everything still retained. Callers that may have missed
     * events should also check {@link #hasGapAfter(long)} because retention can
     * drop older events.
     */
    default List<NaruEvent> replayAfter(long lastSeenSeq, Predicate<NaruEvent> filter) {
        return scan(lastSeenSeq + 1, filter);
    }

    default List<NaruEvent> replayAfter(long lastSeenSeq) {
        return replayAfter(lastSeenSeq, null);
    }

    /**
     * Whether some sequence numbers after {@code lastSeenSeq} are no longer in
     * the log (dropped by retention or never retained), so a cursor-only replay
     * would silently skip them.
     */
    default boolean hasGapAfter(long lastSeenSeq) {
        return false;
    }
}
