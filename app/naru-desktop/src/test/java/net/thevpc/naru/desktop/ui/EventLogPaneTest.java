package net.thevpc.naru.desktop.ui;

import net.thevpc.naru.api.scheduler.NaruEvent;
import net.thevpc.naru.api.scheduler.NaruEventTargets;
import net.thevpc.naru.api.scheduler.NaruRetentionPolicies;
import net.thevpc.naru.desktop.model.EventLogModel;
import net.thevpc.naru.desktop.support.FakeSessionEventLog;
import net.thevpc.naru.desktop.util.EDT;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventLogPaneTest {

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

    private static JTextField filter(Container c) {
        for (Component child : c.getComponents()) {
            if (child instanceof JTextField field) {
                return field;
            }
            if (child instanceof Container inner) {
                JTextField found = filter(inner);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    @Test
    void newestEventOpensFirstAndAChosenEventSurvivesNewArrivals() throws Exception {
        FakeSessionEventLog log = new FakeSessionEventLog();
        log.append(event("one", 6));
        log.append(event("two", 7));
        EventLogModel model = new EventLogModel();
        EventLogPane pane = new EventLogPane(model);

        onEdt(() -> {
            assertTrue(pane.footerText().contains("No session event log is attached"));
            model.attach(log);
            assertEquals(2, pane.visibleRowCount());
            assertEquals(2L, pane.selectedEventSequence(), "the live end opens by default");
            assertEquals("two", model.rows().get(1).name());
            assertTrue(pane.detailText().contains("sequence"), "detail shows labelled fields");
            assertTrue(pane.detailText().contains("two-payload"), "the whole payload is visible");
            assertTrue(pane.summaryText().contains("2 events"));
            assertTrue(pane.summaryText().contains("2 tasks"));
            assertEquals(7L, model.rows().get(1).sourceTid());
            assertTrue(pane.selectEvent(1));
            assertEquals(1L, pane.selectedEventSequence());
            assertTrue(pane.detailText().contains("one-payload"));
        });

        log.append(event("three", 8));
        drain();
        onEdt(() -> {
            assertEquals(3, pane.visibleRowCount());
            assertEquals(1L, pane.selectedEventSequence(),
                    "a reader who opened an event keeps it while newer events arrive above");
            assertTrue(pane.detailText().contains("one-payload"));
            assertTrue(pane.selectEvent(3));
            assertEquals("three", model.rows().get(2).name());
            pane.dispose();
            model.detach();
        });
    }

    @Test
    void filterNarrowsByEventTextAndClearingRestoresEveryRow() throws Exception {
        FakeSessionEventLog log = new FakeSessionEventLog();
        log.append(event("task-spawn", 6));
        log.append(event("thinking-changed", 7));
        log.append(event("task-terminated", 6));
        EventLogModel model = new EventLogModel();
        EventLogPane pane = new EventLogPane(model);
        onEdt(() -> model.attach(log));
        JTextField box = filter(pane);

        onEdt(() -> {
            box.setText("thinking");
            assertEquals(1, pane.visibleRowCount());
            assertEquals(2L, pane.selectedEventSequence());
            assertTrue(pane.summaryText().contains("shown"));
            assertTrue(pane.detailText().contains("thinking-changed"));
        });
        onEdt(() -> {
            box.setText("#6");
            assertEquals(2, pane.visibleRowCount(), "task id in the filter matches both task events");
            assertTrue(pane.selectEvent(1));
        });
        onEdt(() -> {
            box.setText("");
            assertEquals(3, pane.visibleRowCount());
            assertEquals(1L, pane.selectedEventSequence(),
                    "the selected event's row is still selected after clearing the filter");
            pane.dispose();
            model.detach();
        });
    }

    @Test
    void resyncReportsMissingRetainedHistoryInTheFooterAndDetail() throws Exception {
        FakeSessionEventLog log = new FakeSessionEventLog();
        log.append(event("one", 6));
        log.append(event("two", 6));
        log.append(event("three", 6));
        EventLogModel model = new EventLogModel();
        EventLogPane pane = new EventLogPane(model);
        onEdt(() -> model.attach(log));

        log.drop(2);
        onEdt(() -> {
            pane.resync();
            assertEquals(2, pane.visibleRowCount());
            assertTrue(pane.footerText().contains("no longer retained"), pane.footerText());
            assertTrue(pane.footerText().contains("1 event is"), pane.footerText());
            assertTrue(pane.summaryText().contains("cursor #3"), pane.summaryText());
            assertTrue(pane.selectEvent(1));
            assertTrue(pane.detailText().contains("one-payload"));
            assertTrue(pane.selectEvent(3));
            assertTrue(pane.detailText().contains("three-payload"));
            assertFalse(pane.selectEvent(2), "a dropped event cannot be selected");
            pane.dispose();
            model.detach();
        });
    }
}
