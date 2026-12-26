package net.thevpc.naru.desktop.support;

import net.thevpc.naru.api.scheduler.NaruEvent;
import net.thevpc.naru.api.scheduler.NaruEventLogListener;
import net.thevpc.naru.api.scheduler.NaruSessionEventLog;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Test double for the engine event log with the same sequencing, replay and gap semantics as the
 * real implementation. Appends can be silenced for setup that must exist before the model looks.
 */
public final class FakeSessionEventLog implements NaruSessionEventLog {

    private final ConcurrentSkipListMap<Long, NaruEvent> events = new ConcurrentSkipListMap<>();
    private final AtomicLong seq = new AtomicLong();
    private final List<NaruEventLogListener> listeners = new CopyOnWriteArrayList<>();

    @Override
    public void append(NaruEvent event) {
        NaruEvent stored = store(event);
        for (NaruEventLogListener listener : listeners) {
            listener.onEventAppended(stored);
        }
    }

    /** Store an event and advance the sequence without notifying listeners. */
    public NaruEvent appendSilently(NaruEvent event) {
        return store(event);
    }

    private NaruEvent store(NaruEvent event) {
        NaruEvent stored = event.withSeq(seq.incrementAndGet());
        events.put(stored.seq(), stored);
        return stored;
    }

    @Override
    public void addListener(NaruEventLogListener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    @Override
    public void removeListener(NaruEventLogListener listener) {
        listeners.remove(listener);
    }

    public int listenerCount() {
        return listeners.size();
    }

    @Override
    public List<NaruEvent> scan(long fromSeq, Predicate<NaruEvent> filter) {
        return events.tailMap(fromSeq).values().stream()
                .filter(filter == null ? e -> true : filter)
                .collect(Collectors.toList());
    }

    @Override
    public List<NaruEvent> replayAfter(long lastSeenSeq, Predicate<NaruEvent> filter) {
        return scan(lastSeenSeq + 1, filter);
    }

    @Override
    public boolean hasGapAfter(long lastSeenSeq) {
        long current = seq.get();
        if (lastSeenSeq >= current) {
            return false;
        }
        long expected = lastSeenSeq + 1;
        for (Long present : events.tailMap(expected, true).keySet()) {
            if (present > expected) {
                return true;
            }
            expected = present + 1;
        }
        return expected <= current;
    }

    @Override
    public void markConsumed(long seq, long tid) {
        NaruEvent event = events.get(seq);
        if (event != null) {
            event.markConsumed(tid);
        }
    }

    @Override
    public void drop(long seq) {
        events.remove(seq);
    }

    @Override
    public long currentSeq() {
        return seq.get();
    }

    @Override
    public NaruEvent get(long seq) {
        return events.get(seq);
    }

    /** Snapshot of what is still retained, oldest first. */
    public List<NaruEvent> retained() {
        return new ArrayList<>(events.values());
    }
}
