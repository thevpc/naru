package net.thevpc.naru.impl.engine.scheduler;

import net.thevpc.naru.api.scheduler.*;

import java.util.List;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.stream.Collectors;

public class NaruSessionEventLogImpl implements NaruSessionEventLog {
    private final ConcurrentSkipListMap<Long, NaruEvent> log = new ConcurrentSkipListMap<>();
    private final AtomicLong seqCounter = new AtomicLong(0);
    private final NaruEventLogListener listener;
    private final List<NaruEventLogListener> listeners = new CopyOnWriteArrayList<>();

    public NaruSessionEventLogImpl(NaruEventLogListener listener) {
        this.listener = listener;
    }

    public void append(NaruEvent event) {
        NaruEvent newEvent = event.withSeq(seqCounter.incrementAndGet());
        log.put(newEvent.seq(), newEvent);
        if (listener != null) {
            listener.onEventAppended(newEvent);
        }
        for (NaruEventLogListener l : listeners) {
            try {
                l.onEventAppended(newEvent);
            } catch (RuntimeException ignored) {
                // an observer must never fail the event append
            }
        }
    }

    @Override
    public void addListener(NaruEventLogListener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    @Override
    public void removeListener(NaruEventLogListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    @Override
    public List<NaruEvent> scan(long fromSeq, Predicate<NaruEvent> filter) {
        return log.tailMap(fromSeq).values().stream()
                .filter(filter != null ? filter : e -> true)
                .collect(Collectors.toList());
    }

    @Override
    public List<NaruEvent> replayAfter(long lastSeenSeq, Predicate<NaruEvent> filter) {
        return scan(lastSeenSeq + 1, filter);
    }

    @Override
    public boolean hasGapAfter(long lastSeenSeq) {
        long current = seqCounter.get();
        if (lastSeenSeq >= current) {
            return false;
        }
        // Retention can drop a single consumed or expired event while older ones stay retained,
        // so checking only the oldest key misses a hole between the cursor and the tail. Walk the
        // retained keys after the cursor and require the run to be contiguous through currentSeq.
        long expected = lastSeenSeq + 1;
        for (Long present : log.tailMap(expected, true).keySet()) {
            if (present > expected) {
                return true;
            }
            expected = present + 1;
        }
        return expected <= current;
    }

    @Override
    public void markConsumed(long seq, long tid) {
        NaruEvent u = log.get(seq);
        if(u!=null){
            u.markConsumed(tid);
        }
    }

    @Override
    public void drop(long seq) {
        log.remove(seq);
    }

    @Override
    public long currentSeq() {
        return seqCounter.get();
    }

    @Override
    public NaruEvent get(long seq) {
        return log.get(seq);
    }
}
