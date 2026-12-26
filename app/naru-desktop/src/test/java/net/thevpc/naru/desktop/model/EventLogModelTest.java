package net.thevpc.naru.desktop.model;

import net.thevpc.naru.api.scheduler.NaruEvent;
import net.thevpc.naru.api.scheduler.NaruEventTargets;
import net.thevpc.naru.api.scheduler.NaruRetentionPolicies;
import net.thevpc.naru.desktop.support.FakeSessionEventLog;
import net.thevpc.naru.desktop.util.EDT;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventLogModelTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    @BeforeEach
    void strict() {
        EDT.setStrict(true);
    }

    @AfterEach
    void relaxed() {
        EDT.setStrict(false);
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static void onEdt(ThrowingRunnable body) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try {
                body.run();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    private static void drain() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
        });
    }

    private static NaruEvent event(String name, long taskId) {
        Map<String, NElement> payload = new LinkedHashMap<>();
        payload.put("note", NElement.ofString(name + "-payload"));
        return new NaruEvent(name, payload, taskId, -1L, Instant.parse("2026-12-26T10:00:00Z"),
                NaruEventTargets.ofEveryone(), NaruRetentionPolicies.ofDefault());
    }

    private static List<Long> seqs(EventLogModel model) {
        List<Long> out = new ArrayList<>();
        for (EventLogModel.Row row : model.rows()) {
            out.add(row.seq());
        }
        return out;
    }

    @Test
    void attachReplaysRetainedEventsAndFollowsWorkerAppends() throws Exception {
        FakeSessionEventLog log = new FakeSessionEventLog();
        log.append(event("one", 6));
        log.append(event("two", 6));
        EventLogModel model = new EventLogModel();
        AtomicInteger changes = new AtomicInteger();

        onEdt(() -> {
            model.addListener(changes::incrementAndGet);
            model.attach(log);
            assertTrue(model.isAttached());
            assertEquals(List.of(1L, 2L), seqs(model));
            assertEquals(2L, model.cursor());
            assertFalse(model.hasGap());
            assertEquals("one", model.rows().get(0).name());
            assertEquals(6L, model.rows().get(0).sourceTid());
            assertTrue(String.valueOf(model.rows().get(0).payload().get("note"))
                    .contains("one-payload"));
        });

        Thread worker = new Thread(() -> log.append(event("three", 7)), "event-log-test");
        worker.start();
        worker.join();
        drain();

        onEdt(() -> {
            assertEquals(List.of(1L, 2L, 3L), seqs(model));
            assertEquals(3L, model.cursor());
            assertEquals("three", model.rows().get(2).name());
            assertEquals(0, model.missingEvents());
            assertTrue(changes.get() >= 2, "attach and the appended event both notify listeners");
            model.detach();
        });
    }

    @Test
    void aHoleAfterTheCursorTriggersAutomaticResyncAndReportsIt() throws Exception {
        FakeSessionEventLog log = new FakeSessionEventLog();
        log.append(event("one", 6));
        log.append(event("two", 6));
        EventLogModel model = new EventLogModel();
        onEdt(() -> model.attach(log));

        // event 3 existed and was dropped while the cursor was at 2; event 4 then notifies
        log.appendSilently(event("three", 6));
        log.drop(3);
        log.append(event("four", 6));
        drain();

        onEdt(() -> {
            assertEquals(List.of(1L, 2L, 4L), seqs(model), "the hole is preserved, not hidden or shifted");
            assertEquals(4L, model.cursor());
            assertEquals(1, model.missingEvents());
            assertTrue(model.hasGap());
            assertEquals(1, model.resyncs(), "recovering from a gap counts as a resync");
            model.detach();
        });
    }

    @Test
    void explicitResyncReloadsRetainedEventsAndCountsMissingSequences() throws Exception {
        FakeSessionEventLog log = new FakeSessionEventLog();
        log.append(event("one", 6));
        log.append(event("two", 6));
        log.append(event("three", 6));
        EventLogModel model = new EventLogModel();
        onEdt(() -> model.attach(log));

        log.drop(2);
        onEdt(() -> {
            model.resync();
            assertEquals(List.of(1L, 3L), seqs(model));
            assertEquals(3L, model.cursor());
            assertEquals(1, model.missingEvents());
            assertEquals(1, model.resyncs());
            assertTrue(model.hasGap());
        });

        log.drop(1);
        onEdt(() -> {
            model.resync();
            assertEquals(List.of(3L), seqs(model));
            assertEquals(3L, model.cursor());
            assertEquals(2, model.missingEvents());
            assertEquals(2, model.resyncs());
        });

        log.append(event("four", 6));
        drain();
        onEdt(() -> {
            assertEquals(List.of(3L, 4L), seqs(model));
            assertEquals(4L, model.cursor());
            assertEquals(2, model.missingEvents(), "older missing history stays visible after new events");
            model.detach();
        });
    }

    @Test
    void initialAttachReportsEventsAlreadyExpiredBeforeTheFirstRetainedOne() throws Exception {
        FakeSessionEventLog log = new FakeSessionEventLog();
        for (int i = 1; i <= 5; i++) {
            log.appendSilently(event("e" + i, 6));
        }
        log.drop(1);
        log.drop(2);
        EventLogModel model = new EventLogModel();

        onEdt(() -> {
            model.attach(log);
            assertEquals(List.of(3L, 4L, 5L), seqs(model));
            assertEquals(5L, model.cursor());
            assertEquals(2, model.missingEvents());
            assertTrue(model.hasGap());
            assertEquals(0, model.resyncs(), "initial replay is not an explicit recovery");
            model.detach();
        });
    }

    @Test
    void detachRemovesTheBridgeAndClearsTheProjection() throws Exception {
        FakeSessionEventLog log = new FakeSessionEventLog();
        log.append(event("one", 6));
        EventLogModel model = new EventLogModel();
        onEdt(() -> model.attach(log));
        assertEquals(1, log.listenerCount());

        onEdt(() -> {
            model.detach();
            assertFalse(model.isAttached());
            assertTrue(model.rows().isEmpty());
            assertEquals(0L, model.cursor());
            assertEquals(0, model.missingEvents());
        });
        assertEquals(0, log.listenerCount());

        log.append(event("two", 6));
        drain();
        onEdt(() -> assertTrue(model.rows().isEmpty(), "a detached model ignores later appends"));
    }

    @Test
    void rowCapKeepsTheNewestRowsAndCountsWhatItTrimmed() throws Exception {
        FakeSessionEventLog log = new FakeSessionEventLog();
        EventLogModel model = new EventLogModel(3);
        onEdt(() -> model.attach(log));
        for (int i = 1; i <= 5; i++) {
            log.append(event("e" + i, 6));
        }
        drain();

        onEdt(() -> {
            assertEquals(List.of(3L, 4L, 5L), seqs(model));
            assertEquals(5L, model.cursor());
            assertEquals(2, model.trimmedEvents());
            assertFalse(model.hasGap(), "panel trimming is not engine retention loss");
            model.detach();
        });
    }
}
