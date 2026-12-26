package net.thevpc.naru.desktop.model;

import net.thevpc.naru.api.scheduler.NaruEvent;
import net.thevpc.naru.api.scheduler.NaruEventLogListener;
import net.thevpc.naru.api.scheduler.NaruSessionEventLog;
import net.thevpc.naru.desktop.util.EDT;
import net.thevpc.nuts.elem.NElement;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The event-log view-model behind the desktop's Events inspector (plan Phase 3 / E4).
 *
 * <p>EDT-confined and Swing-free, like the other desktop view-models. It binds to the session's
 * {@link NaruSessionEventLog}, replays what the engine already retained from a sequence cursor, and
 * follows future appends through the log listener. A caller can force a full resync at any time.
 *
 * <p>The engine appends and drops events on scheduler worker threads. The listener therefore only
 * schedules a pull on the EDT; the pull itself reads the log in sequence order. If retention
 * removed an event past the cursor, or the log was replaced/rewound, the model reloads all retained
 * events and records how many source sequences are missing instead of silently skipping them.
 */
public final class EventLogModel {

    /** Default row ceiling for the panel; the engine retention policy is still the source of truth. */
    public static final int DEFAULT_MAX_ROWS = 2_000;

    /** One immutable snapshot of an engine event, as the list and detail pane read it. */
    public record Row(long seq, String name, Instant firedAt, long sourceTid, long sourcePid,
                      int visited, int consumed, Map<String, NElement> payload) {

        public Row {
            payload = payload == null ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(payload));
        }

        public boolean sessionScoped() {
            return sourceTid < 0;
        }

        /** Case-folded haystack for the panel filter. */
        public String filterKey() {
            return (seq + " " + name + " task #" + sourceTid + " " + payload)
                    .toLowerCase(Locale.ROOT);
        }
    }

    public interface Listener {
        void eventLogChanged();
    }

    private final int maxRows;
    private final List<Row> rows = new ArrayList<>();
    private final List<Listener> listeners = new ArrayList<>();
    private NaruSessionEventLog log;
    private NaruEventLogListener bridge;
    private boolean attached;
    /**
     * Highest sequence already reflected in {@link #rows}. Appends after this are pulled through
     * {@link NaruSessionEventLog#replayAfter(long)}; drops past it trigger a full resync.
     */
    private long cursor;
    /** Events that existed in the engine log but are no longer retained there. */
    private int missingEvents;
    /** Rows dropped by this model's own row cap (the engine still retains them until retention). */
    private int trimmedEvents;
    /** Full reloads caused by an explicit resync or by detecting a gap/rewind. */
    private int resyncs;
    private volatile boolean pullScheduled;

    private final Runnable pullOnEdt = () -> {
        pullScheduled = false;
        pull();
    };

    public EventLogModel() {
        this(DEFAULT_MAX_ROWS);
    }

    EventLogModel(int maxRows) {
        this.maxRows = Math.max(1, maxRows);
    }

    // ── binding ───────────────────────────────────────────────────────────────

    /**
     * Bind to the session's event log, replay retained events and subscribe to future appends.
     * Passing the same log again pulls any events not yet read; passing null detaches.
     */
    public void attach(NaruSessionEventLog next) {
        EDT.check("EventLogModel.attach");
        if (this.log == next && attached) {
            pull();
            return;
        }
        detach();
        this.log = next;
        if (next == null) {
            return;
        }
        bridge = event -> schedulePull();
        next.addListener(bridge);
        attached = true;
        reload(false);
    }

    /** Stop following the log and clear the projection. */
    public void detach() {
        EDT.check("EventLogModel.detach");
        if (log != null && bridge != null) {
            try {
                log.removeListener(bridge);
            } catch (RuntimeException ignored) {
                // a stopped session's log still stays readable; nothing left to unsubscribe anyway
            }
        }
        bridge = null;
        log = null;
        attached = false;
        boolean hadRows = !rows.isEmpty() || missingEvents > 0 || cursor > 0;
        rows.clear();
        cursor = 0;
        missingEvents = 0;
        trimmedEvents = 0;
        resyncs = 0;
        if (hadRows) {
            fire();
        }
    }

    /**
     * Reload every event the engine still retains, recompute the cursor and gaps, and count the
     * operation. Called by the Resync button and automatically when a gap or rewind is detected.
     */
    public void resync() {
        EDT.check("EventLogModel.resync");
        reload(true);
    }

    /**
     * Read any events appended after the current cursor. Called automatically by the listener; a
     * manual call is useful after a caller knows retention just ran.
     */
    public void refresh() {
        EDT.check("EventLogModel.refresh");
        pull();
    }

    private void schedulePull() {
        if (pullScheduled) {
            return;
        }
        pullScheduled = true;
        EDT.invoke(pullOnEdt);
    }

    /**
     * Pull from the cursor. A gap or a rewound log cannot be appended to incrementally, so both
     * collapse into {@link #reload(boolean)}.
     */
    private void pull() {
        NaruSessionEventLog owner = log;
        if (owner == null) {
            return;
        }
        boolean gap;
        long current;
        try {
            current = owner.currentSeq();
            gap = current < cursor || owner.hasGapAfter(cursor);
        } catch (RuntimeException ignored) {
            return;
        }
        if (gap) {
            reload(true);
            return;
        }
        if (current == cursor) {
            return;
        }
        List<NaruEvent> newer;
        try {
            newer = owner.replayAfter(cursor);
        } catch (RuntimeException ignored) {
            return;
        }
        if (newer == null || newer.isEmpty()) {
            return;
        }
        boolean changed = false;
        long expected = cursor + 1;
        for (NaruEvent event : newer) {
            if (event == null || event.seq() <= cursor) {
                continue;
            }
            if (event.seq() > expected) {
                // a drop raced the hasGapAfter check; rebuild so the gap is reported, not skipped
                reload(true);
                return;
            }
            rows.add(snapshot(event));
            cursor = event.seq();
            expected = cursor + 1;
            changed = true;
        }
        if (!changed) {
            return;
        }
        trimRows();
        fire();
    }

    private void reload(boolean countAsResync) {
        NaruSessionEventLog owner = log;
        List<NaruEvent> retained;
        long current;
        if (owner == null) {
            retained = List.of();
            current = 0;
        } else {
            try {
                retained = owner.scan(0, null);
                current = owner.currentSeq();
            } catch (RuntimeException ignored) {
                retained = List.of();
                current = 0;
            }
        }
        int oldMissing = missingEvents;
        int oldSize = rows.size();
        long oldCursor = cursor;
        rows.clear();
        missingEvents = 0;
        long expected = 1;
        long last = 0;
        if (retained != null) {
            for (NaruEvent event : retained) {
                if (event == null) {
                    continue;
                }
                long seq = event.seq();
                if (seq > expected) {
                    missingEvents = addCapped(missingEvents, seq - expected);
                }
                rows.add(snapshot(event));
                expected = Math.max(expected, seq + 1);
                last = Math.max(last, seq);
            }
        }
        if (current >= expected) {
            missingEvents = addCapped(missingEvents, current - expected + 1);
        }
        cursor = Math.max(current, last);
        trimRows();
        if (countAsResync) {
            resyncs++;
        }
        boolean changed = countAsResync
                || oldMissing != missingEvents
                || oldSize != rows.size()
                || oldCursor != cursor;
        if (changed) {
            fire();
        }
    }

    private void trimRows() {
        while (rows.size() > maxRows) {
            rows.remove(0);
            trimmedEvents++;
        }
    }

    private static int addCapped(int current, long extra) {
        if (extra <= 0) {
            return current;
        }
        long sum = (long) current + extra;
        return sum >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) sum;
    }

    private static Row snapshot(NaruEvent event) {
        return new Row(
                event.seq(),
                event.name(),
                event.firedAt(),
                event.sourceTid(),
                event.sourcePid(),
                event.visitedCount(),
                event.consumedCount(),
                event.payload());
    }

    // ── reads ─────────────────────────────────────────────────────────────────

    public boolean isAttached() {
        return attached;
    }

    /** Chronological, oldest first. Widgets reverse this to show the live end at the top. */
    public List<Row> rows() {
        return List.copyOf(rows);
    }

    /** Highest engine sequence reflected by the model, or 0 before anything was seen. */
    public long cursor() {
        return cursor;
    }

    /** Sequences that existed at the engine but are no longer retained there. */
    public int missingEvents() {
        return missingEvents;
    }

    /** Older rows evicted by this model's own row cap. */
    public int trimmedEvents() {
        return trimmedEvents;
    }

    /** Explicit resyncs plus automatic gap/rewind recoveries since attach. */
    public int resyncs() {
        return resyncs;
    }

    public boolean hasGap() {
        return missingEvents > 0;
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    private void fire() {
        for (Listener listener : new ArrayList<>(listeners)) {
            listener.eventLogChanged();
        }
    }
}
