package net.thevpc.naru.desktop.ui;

import net.thevpc.naru.api.agent.NaruLogMode;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.desktop.host.InteractionHost;
import net.thevpc.naru.desktop.support.TestHosts;
import net.thevpc.naru.desktop.host.TranscriptEvent;
import net.thevpc.naru.desktop.model.NaruSessionModel;
import net.thevpc.naru.desktop.util.EDT;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.log.NMsgIntent;
import net.thevpc.nuts.text.NMsg;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JEditorPane;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the chat column does while an answer streams. The host flushes at 30 Hz, so every one of
 * those ticks reaches the pane as a text-only change. A refresh touches only the rows that grew,
 * and reuses the card already on screen when it can — the model's answer is on screen as it is
 * written, not only once it is finished.
 * <p>
 * Unstarted {@link NaruSessionModel} on purpose, like {@link TaskMonitorTest}: the pane talks to
 * the model and the transcript, and a booted engine would only add 3 minutes to prove the same
 * thing.
 */
class TranscriptPaneStreamTest {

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

    private NaruSessionModel model;
    private InteractionHost host;
    private TranscriptPane pane;

    @AfterEach
    void dispose() throws Exception {
        if (pane != null) {
            onEdt(() -> pane.dispose());
        }
    }

    private void buildPane() throws Exception {
        onEdt(() -> {
            host = TestHosts.newHost();
            model = new NaruSessionModel(() -> null,
                    NPath.ofTempFolder("naru-desktop-transcript-stream-" + System.nanoTime()), host);
            pane = new TranscriptPane(model);
        });
    }

    /** The card column inside the transcript's single scroll pane. */
    private Container cards() {
        return (Container) pane.scrollPane().getViewport().getView();
    }

    @Test
    void aStreamingAnswerIsShownAndStaysTheSameCardWhileItGrows() throws Exception {
        buildPane();
        onEdt(() -> {
            // one visible conversation card — a stored user message — then the first fragment
            // of a model answer, which this pane shows: the answer is the conversation
            model.onBatch(List.of(
                    new TranscriptEvent.Message("u1", 1, 1, NaruMessage.user("hello")),
                    new TranscriptEvent.Chunk("m1", NaruLogMode.MODEL_RESPONSE, "one", false, 1)), host);
            assertEquals(2, pane.rowCount(), "the streamed answer is a row of its own, by default");
            Component card = cards().getComponent(2);
            int components = cards().getComponentCount();

            // the answer keeps streaming: the row grows in place, nothing else is rebuilt
            for (int i = 0; i < 20; i++) {
                model.onBatch(List.of(
                        new TranscriptEvent.Chunk("m1", NaruLogMode.MODEL_RESPONSE, "tok" + i, false, 1)), host);
            }
            assertEquals(2, pane.rowCount());
            assertSame(card, cards().getComponent(2),
                    "the streamed answer card is reused rather than destroyed and re-created per tick");
            assertEquals(components, cards().getComponentCount());
            assertTrue(pane.cellTextAt(1).contains("tok19"),
                    "every fragment lands in the visible answer row");
        });
    }

    @Test
    void theStoredAnswerPromotesTheStreamedRowInsteadOfAddingASecondCard() throws Exception {
        buildPane();
        onEdt(() -> {
            model.onBatch(List.of(
                    new TranscriptEvent.Chunk("m1", NaruLogMode.MODEL_RESPONSE, "the answer", true, 1)), host);
            assertEquals(1, pane.rowCount());
            // the durable copy of the same answer arrives with a different id: the streamed row
            // becomes the model's card instead of the text appearing twice
            model.onBatch(List.of(
                    new TranscriptEvent.Message("stored-1-9", 1, 9, NaruMessage.assistant("the answer"))), host);
            assertEquals(1, pane.rowCount(), "one answer, one card");
            assertTrue(pane.cellTextAt(0).contains("the answer"));
        });
    }

    @Test
    void aVisibleStreamingBlockIsRefreshedInPlace() throws Exception {
        buildPane();
        onEdt(() -> {
            // thinking is not filtered out of the conversation, so its row must grow
            model.onBatch(List.of(
                    new TranscriptEvent.Chunk("t1", NaruLogMode.MODEL_THINKING, "think", false)), host);
            assertEquals(1, pane.rowCount());
            Component card = cards().getComponent(0);

            for (int i = 0; i < 20; i++) {
                model.onBatch(List.of(
                        new TranscriptEvent.Chunk("t1", NaruLogMode.MODEL_THINKING, "-tick", false)), host);
            }
            assertSame(card, cards().getComponent(0),
                    "the streaming row is updated in place, not re-created");
            assertTrue(pane.cellTextAt(0).contains("think-tick-tick"),
                    "every fragment lands in the row");
        });
    }

    @Test
    void aStreamingAnswerRendersMarkdownWhileItIsStillOpen() throws Exception {
        buildPane();
        onEdt(() -> model.onBatch(List.of(
                new TranscriptEvent.Chunk("m1", NaruLogMode.MODEL_RESPONSE,
                        "## Plan\n\nUse **bold** now", true, 1)), host));

        String first = awaitBodyHtml(html -> html.contains("Plan")
                && html.contains("<b>bold</b>") && !html.contains("## Plan"));
        assertFalse(first.contains("## Plan"), "heading markers are gone while streaming: " + first);

        onEdt(() -> model.onBatch(List.of(
                new TranscriptEvent.Chunk("m1", NaruLogMode.MODEL_RESPONSE,
                        "\n\n```java\nint x = 1;\n```", false, 1)), host));
        String second = awaitBodyHtml(html -> html.contains("int x = 1;")
                && !html.contains("```"));
        assertTrue(second.contains("int x = 1;"), second);
        assertFalse(second.contains("```"), "the fence markers are gone while streaming: " + second);
        assertTrue(pane.cellTextAt(0).contains("Use **bold** now"),
                "the block still holds the Markdown source");
    }

    private String awaitBodyHtml(java.util.function.Predicate<String> ready) throws Exception {
        long until = System.currentTimeMillis() + 10_000;
        String html = "";
        while (System.currentTimeMillis() < until) {
            String[] out = new String[1];
            SwingUtilities.invokeAndWait(() -> {
                for (int i = 0; i < cards().getComponentCount(); i++) {
                    if (cards().getComponent(i) instanceof JPanel card
                            && card.getClientProperty("transcript.body") instanceof JEditorPane body) {
                        out[0] = body.getText();
                        return;
                    }
                }
                out[0] = "";
            });
            html = out[0] == null ? "" : out[0];
            if (ready.test(html)) {
                return html;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("the streamed Markdown never rendered; last html: " + html);
    }

    @Test
    void theLogsTabKeepsTheStoredConversationInsteadOfGoingBlank() throws Exception {
        // A restarted session has only durable messages — the raw engine output the Logs tab
        // normally shows is not persisted. Hiding messages there left the tab empty after a
        // restart, which read as "the log was lost". It is the whole record, so it keeps them.
        onEdt(() -> {
            host = TestHosts.newHost();
            model = new NaruSessionModel(() -> null,
                    NPath.ofTempFolder("naru-desktop-transcript-logs"), host);
            pane = new TranscriptPane(model, false);
        });
        onEdt(() -> {
            model.onBatch(List.of(
                    new TranscriptEvent.Message("restored-1-1", 1, 1, NaruMessage.user("hi")),
                    new TranscriptEvent.Message("restored-1-2", 1, 2, NaruMessage.assistant("hello"))), host);
            assertEquals(2, pane.rowCount(), "the restored conversation is in the log");
            assertTrue(pane.cellTextAt(0).contains("hi"));
            assertTrue(pane.cellTextAt(1).contains("hello"));
        });
    }

    @Test
    void debugProgressNotesStayOutOfTheConversationUntilTheReaderAsksForThem() throws Exception {
        buildPane();
        onEdt(() -> {
            model.onBatch(List.of(
                    new TranscriptEvent.Message("u1", 1, 1, NaruMessage.user("hello")),
                    new TranscriptEvent.Message("d1", 1, 2, NaruMessage.engine(
                            NMsg.ofC("[1] inbox 2").asDebug().withIntent(NMsgIntent.PROGRESS)))), host);
            assertEquals(1, pane.rowCount(),
                    "a debug progress note is stored history, not conversation: Info hides it");
            assertTrue(pane.cellTextAt(0).contains("hello"));

            pane.setLevelFilter("Debug");
            assertEquals(2, pane.rowCount(), "Debug reveals the engine's debug notes");
            assertTrue(pane.cellTextAt(1).contains("inbox 2"));

            pane.setLevelFilter("Info");
            assertEquals(1, pane.rowCount(), "and going back to Info hides them again");
        });
    }

    @Test
    void finerInvokeProgressLinesStayOutOfTheConversationUntilDebugIsChosen() throws Exception {
        buildPane();
        onEdt(() -> {
            model.onBatch(List.of(
                    new TranscriptEvent.Message("u1", 1, 1, NaruMessage.user("hello")),
                    new TranscriptEvent.Message("i1", 1, 2, NaruMessage.engine(
                            NMsg.ofC("[1] invoke : %s", "/print hi")
                                    .asFiner().withIntent(NMsgIntent.PROGRESS)))), host);
            assertEquals(1, pane.rowCount(),
                    "a FINER invoke line is engine progress, not conversation: Info hides it");
            assertTrue(pane.cellTextAt(0).contains("hello"));

            pane.setLevelFilter("Debug");
            assertEquals(2, pane.rowCount(), "Debug raises the floor enough to show FINER lines");
            assertTrue(pane.cellTextAt(1).contains("invoke :"), pane.cellTextAt(1));

            pane.setLevelFilter("Info");
            assertEquals(1, pane.rowCount(), "and Info hides it again");
        });
    }

    @Test
    void aLongThinkingItemStartsCollapsedAndTheUserCanSeeItAll() throws Exception {
        buildPane();
        onEdt(() -> {
            model.onBatch(List.of(new TranscriptEvent.Chunk("t1",
                    NaruLogMode.MODEL_THINKING, "line 0", false)), host);
            StringBuilder rest = new StringBuilder();
            for (int i = 1; i < 300; i++) {
                rest.append('\n').append("line ").append(i);
            }
            model.onBatch(List.of(new TranscriptEvent.Chunk("t1",
                    NaruLogMode.MODEL_THINKING, rest.toString(), false)), host);
            JPanel card = bodyCard();
            JEditorPane body = (JEditorPane) card.getClientProperty("transcript.body");
            assertTrue(body.getText().contains("line 2"), "the short preview is on screen");
            assertFalse(body.getText().contains("line 3"),
                    "thinking is collapsed by default: only the preview is measured");
            JButton more = (JButton) card.getClientProperty("transcript.more");
            assertTrue(more.isVisible());
            assertTrue(more.getText().contains("297 more lines"), more.getText());
            more.doClick();
            assertTrue(body.getText().contains("line 299"), "the control unfolds the whole answer");
            assertTrue(scrollsBody(card),
                    "a body this long is hosted in its own capped scrollport");
            more.doClick();
            assertFalse(body.getText().contains("line 3"), "and folds it back to the preview");
            assertFalse(scrollsBody(card));
        });
    }

    @Test
    void aBodyThatFitsIsNotFolded() throws Exception {
        buildPane();
        onEdt(() -> {
            model.onBatch(List.of(new TranscriptEvent.Chunk("t1",
                    NaruLogMode.MODEL_THINKING, "one line", false)), host);
            JButton more = (JButton) bodyCard().getClientProperty("transcript.more");
            assertTrue(!more.isVisible(), "a short body has nothing to unfold");
        });
    }

    @Test
    void anOutputItemFoldsAtItsHeadAndScrollsOnlyWhenExpanded() throws Exception {
        buildPane();
        onEdt(() -> {
            model.onBatch(List.of(new TranscriptEvent.Chunk("s1",
                    NaruLogMode.SCRIPT, lines(60), false)), host);
            JPanel card = bodyCard();
            JEditorPane body = (JEditorPane) card.getClientProperty("transcript.body");
            assertTrue(body.getText().contains("line 11"), "the folded head is on screen");
            assertFalse(body.getText().contains("line 12"), "the tail is measured only on request");
            JButton more = (JButton) card.getClientProperty("transcript.more");
            assertTrue(more.getText().contains("48 more lines"), more.getText());
            assertFalse(scrollsBody(card), "a folded head is small enough to stay inline");

            more.doClick();
            assertTrue(body.getText().contains("line 59"));
            assertTrue(scrollsBody(card), "the full 60-line body gets its own scrollport");
            more.doClick();
            assertFalse(body.getText().contains("line 12"), "and folds back to the head");
        });
    }

    @Test
    void aWheelOverAnExpandedBodyContinuesInTheColumnAtItsEnd() throws Exception {
        buildPane();
        onEdt(() -> {
            model.onBatch(List.of(new TranscriptEvent.Chunk("s1",
                    NaruLogMode.SCRIPT, lines(60), false)), host);
            JPanel card = bodyCard();
            ((JButton) card.getClientProperty("transcript.more")).doClick();
            assertTrue(scrollsBody(card));
            JScrollPane inner = (JScrollPane) ((JPanel) card
                    .getClientProperty("transcript.bodyHost")).getComponent(0);
            JScrollBar bodyBar = inner.getVerticalScrollBar();
            // The scroller is laid out by a real window; here its bar has no extent yet, so give
            // it a stable model that puts the end of the body at the cursor.
            bodyBar.setModel(new javax.swing.DefaultBoundedRangeModel(90, 10, 0, 100));
            JScrollBar columnBar = pane.scrollPane().getVerticalScrollBar();
            columnBar.setModel(new javax.swing.DefaultBoundedRangeModel(0, 10, 0, 100));
            // The pane is laid out by hand in these tests, so the scroll pane has not decided
            // yet that its bar is needed; in a real window it is visible by the time a wheel runs.
            columnBar.setVisible(true);
            int step = 3 * columnBar.getUnitIncrement();
            assertTrue(step > 0, "the column's wheel step must be positive");
            inner.dispatchEvent(new java.awt.event.MouseWheelEvent(
                    inner, java.awt.event.MouseEvent.MOUSE_WHEEL, System.currentTimeMillis(),
                    0, 10, 10, 1, false, 0, 3, 1));

            assertEquals(step, columnBar.getValue(),
                    "a wheel at the body's end moves the transcript column instead of stopping");
        });
    }

    @Test
    void aCollapsedItemThatFitsWhenExpandedStillOffersViewLess() throws Exception {
        buildPane();
        onEdt(() -> {
            model.onBatch(List.of(new TranscriptEvent.Chunk("t1",
                    NaruLogMode.MODEL_THINKING, lines(30), false)), host);
            JPanel card = bodyCard();
            JEditorPane body = (JEditorPane) card.getClientProperty("transcript.body");
            JButton more = (JButton) card.getClientProperty("transcript.more");
            assertTrue(more.isVisible());
            assertTrue(more.getText().contains("27 more lines"), more.getText());

            more.doClick();
            assertTrue(body.getText().contains("line 29"), "all 30 lines are there once unfolded");
            assertTrue(more.isVisible(), "a 30-line item still needs a labelled way back");
            assertTrue(more.getText().contains("view less"), more.getText());

            more.doClick();
            assertFalse(body.getText().contains("line 3"), "and it returns to the short preview");
        });
    }

    /**
     * The ladder the fold controls promise: putting an item away makes it smaller, and opening it
     * makes it bigger. A folded head measured in source lines used to come out at three times the
     * height of the capped scrollport an expanded body gets, so "view more" shrank the card and
     * "view less" grew it — which read as the control doing nothing but moving the page.
     */
    @Test
    void foldingAnItemAlwaysMakesItShorterThanOpeningIt() throws Exception {
        buildPane();
        onEdt(() -> {
            model.onBatch(List.of(new TranscriptEvent.Chunk("s1",
                    NaruLogMode.SCRIPT, lines(300), false)), host);
            JPanel card = bodyCard();
            JEditorPane body = (JEditorPane) card.getClientProperty("transcript.body");
            int foldedHeight = measuredHeight(body);
            ((JButton) card.getClientProperty("transcript.more")).doClick();
            JPanel host = (JPanel) card.getClientProperty("transcript.bodyHost");
            int expandedHeight = measuredHeight(host);
            assertTrue(foldedHeight > 0 && expandedHeight > 0,
                    "both states measured: " + foldedHeight + "/" + expandedHeight);
            assertTrue(foldedHeight < HtmlPanes.SCROLL_HEIGHT,
                    "a folded head must fit inside the pane an opened body gets, but was "
                            + foldedHeight + " of " + HtmlPanes.SCROLL_HEIGHT);
            assertTrue(foldedHeight < expandedHeight, "opening an item makes it taller: "
                    + foldedHeight + " folded against " + expandedHeight + " opened");
        });
    }

    /** A body's height once it has been given the card's width, which is what makes it wrap. */
    private static int measuredHeight(JEditorPane body) {
        body.setSize(700, 10);
        return body.getPreferredSize().height;
    }

    private static int measuredHeight(java.awt.Container host) {
        for (Component c : host.getComponents()) {
            c.setSize(700, 10);
            if (c instanceof JScrollPane scroller) {
                scroller.getViewport().setViewSize(new java.awt.Dimension(700, 10));
                return scroller.getPreferredSize().height;
            }
        }
        return 0;
    }

    private static String lines(int count) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (i > 0) text.append('\n');
            text.append("line ").append(i);
        }
        return text.toString();
    }

    /** The one card in the column that owns a foldable transcript body. */
    private JPanel bodyCard() {
        Container column = cards();
        for (int i = 0; i < column.getComponentCount(); i++) {
            if (column.getComponent(i) instanceof JPanel card
                    && card.getClientProperty("transcript.body") != null) {
                return card;
            }
        }
        StringBuilder seen = new StringBuilder();
        for (int i = 0; i < column.getComponentCount(); i++) {
            seen.append(column.getComponent(i).getClass().getSimpleName()).append(' ');
        }
        throw new AssertionError("no transcript card with a body was built; rows="
                + pane.rowCount() + " window=" + pane.visibleRange() + " components=" + seen);
    }

    /** True while the card hosts its body in the capped vertical scroller. */
    private static boolean scrollsBody(JPanel card) {
        if (card.getClientProperty("transcript.bodyHost") instanceof JPanel host
                && host.getComponentCount() == 1) {
            return host.getComponent(0) instanceof JScrollPane;
        }
        return false;
    }

    private void onEdt(ThrowingRunnable body) throws Exception {
        Exception[] failure = new Exception[1];
        SwingUtilities.invokeAndWait(() -> {
            try {
                body.run();
            } catch (Exception e) {
                failure[0] = e;
            }
        });
        if (failure[0] != null) {
            throw failure[0];
        }
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
