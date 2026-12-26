package net.thevpc.naru.desktop.render;

import net.thevpc.naru.desktop.model.BlockStyle;
import net.thevpc.naru.desktop.model.TranscriptBlock;
import net.thevpc.naru.desktop.model.TranscriptModel;

import javax.swing.SwingUtilities;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;

/**
 * Renders the display HTML for transcript blocks on a background thread and caches the result on
 * the block, then asks the view to repaint the affected rows.
 * <p>
 * This class exists because of a Phase 0 measurement: a per-row HTML cell costs 14.8 s over a
 * 50 000-row load (EDT ping 2.5 s average, 23 s backlog) against 26 ms for a plain-text cell.
 * So rendering is (a) never done on the EDT, (b) done at most once per snapshot with open blocks
 * coalesced to the latest text, and (c) driven by what the viewport actually shows rather than by
 * every block in history.
 * <p>
 * Closed blocks are rendered once and its cached html becomes the final truth
 * ({@link TranscriptBlock#htmlIsCurrent()}). Open streaming blocks are rendered in snapshots: a
 * worker renders latest text and publishes only while that text still matches the block, then
 * schedules one follow-up if more tokens arrived in the meantime. A token stream therefore costs
 * at most one background render per completed pass, never one render per token and never an HTML
 * parse on the EDT.
 * <p>
 * Markdown blocks go through {@link MarkdownHtml}; the rest get their text through
 * {@link TextHtml#codeBlock}, which wraps at the pane width instead of running off it.
 * <p>
 * The queue is bounded and lossy on purpose: a block that is skipped simply stays plain text,
 * which is the correct degradation, whereas an unbounded queue behind a 50 000-block transcript
 * would be a memory leak with extra steps.
 */
public final class MarkdownRenderer {

    public interface Callback {
        /** Rows whose cached html changed; called on the EDT. */
        void rowsChanged(List<TranscriptBlock> changed);
    }

    private static final int QUEUE_CAPACITY = 2048;

    /** One immutable snapshot of a block, taken on the caller thread. */
    private record Job(TranscriptBlock block, String text, int length) {
    }

    private final BlockingQueue<Job> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final Set<String> scheduled = Collections.synchronizedSet(new HashSet<>());
    private final Thread worker;
    private volatile boolean running = true;
    private volatile Callback callback;

    public MarkdownRenderer(Callback callback) {
        this.callback = callback;
        this.worker = new Thread(this::loop, "naru-markdown-renderer");
        this.worker.setDaemon(true);
        this.worker.start();
    }

    public void setCallback(Callback callback) {
        this.callback = callback;
    }

    /** Ask for a closed {@code block} to be rendered, provided its text can change no more. */
    public void request(TranscriptBlock block) {
        if (block == null || !block.isClosed() || block.htmlIsCurrent()) {
            return;
        }
        if (block.length() == 0) {
            block.setHtml("", 0);
            return;
        }
        enqueue(block);
    }

    /**
     * Ask for an open (or closed) block to be rendered from its current text. Coalesces by block
     * id, so while one snapshot is queued or rendering, further tokens do not add work; when the
     * snapshot lands the renderer schedules the next pass only if the text grew.
     */
    public void requestStreaming(TranscriptBlock block) {
        if (block == null) {
            return;
        }
        if (block.isClosed()) {
            request(block);
            return;
        }
        if (block.htmlCoversText()) {
            return;
        }
        if (block.length() == 0) {
            return;
        }
        enqueue(block);
    }

    private void enqueue(TranscriptBlock block) {
        if (!scheduled.add(block.id())) {
            return;
        }
        // Take the text snapshot now, on the caller thread, instead of reading a mutable
        // StringBuilder from the worker while the EDT appends to it.
        if (!queue.offer(new Job(block, block.text(), block.length()))) {
            scheduled.remove(block.id());
        }
    }

    /** Render everything currently worth rendering that the viewport shows. */
    public void requestVisible(TranscriptModel model, int firstRow, int lastRow) {
        if (lastRow < firstRow) {
            return;
        }
        int size = model.visibleSize();
        for (int row = Math.max(0, firstRow); row <= Math.min(size - 1, lastRow); row++) {
            TranscriptBlock block = model.visibleAt(row);
            if (block != null && block.isClosed()) {
                request(block);
            } else if (block != null && BlockStyle.forBlock(block).markdown()) {
                requestStreaming(block);
            }
        }
    }

    private void loop() {
        while (running) {
            Job job;
            try {
                job = queue.take();
            } catch (InterruptedException e) {
                return;
            }
            TranscriptBlock b = job.block();
            String html = BlockStyle.forBlock(b).markdown()
                    ? MarkdownHtml.toHtml(job.text())
                    : TextHtml.codeBlock(job.text());
            SwingUtilities.invokeLater(() -> publish(job, html));
        }
    }

    private void publish(Job job, String html) {
        TranscriptBlock b = job.block();
        boolean matches = b.length() == job.length();
        boolean changed = false;
        if (matches && (b.isClosed() || !b.htmlCoversText())) {
            b.setHtml(html, job.length());
            changed = true;
        }
        // Closed blocks keep the cache forever; a streaming block that grew while rendering needs
        // exactly one follow-up pass, not one pass per token that arrived in the meantime.
        scheduled.remove(b.id());
        if (!b.isClosed() && (!matches || !b.htmlCoversText())) {
            requestStreaming(b);
        }
        Callback c = callback;
        if (c != null && changed) {
            c.rowsChanged(List.of(b));
        }
    }

    public void shutdown() {
        running = false;
        worker.interrupt();
    }

    public int pending() {
        return queue.size();
    }
}
