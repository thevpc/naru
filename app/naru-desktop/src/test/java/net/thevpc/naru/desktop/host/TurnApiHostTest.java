package net.thevpc.naru.desktop.host;

import net.thevpc.naru.api.agent.NaruInput;
import net.thevpc.naru.api.agent.NaruInputRequest;
import net.thevpc.naru.api.agent.NaruLogMode;
import net.thevpc.naru.api.agent.NaruPendingInput;
import net.thevpc.naru.api.agent.NaruSessionHandle;
import net.thevpc.naru.api.agent.NaruToolCallEvent;
import net.thevpc.naru.api.agent.NaruTurn;
import net.thevpc.naru.api.agent.NaruTurnEvent;
import net.thevpc.naru.api.agent.NaruTurnResult;
import net.thevpc.naru.api.model.NaruToolCall;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.text.NMsgSnapshot;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TurnApiHostTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    @Test
    void buildConfiguresTheBuilderAndReturnsTheHandle() {
        NPath dir = NPath.ofTempFolder("naru-turn-host-build-" + System.nanoTime());
        NaruWorkspace ws = NaruWorkspace.of();
        ws.projectDirectory(dir);
        TurnApiHost host = new TurnApiHost();
        NaruSessionHandle handle = host.build(ws.newSession()
                .sessionDir(dir)
                .configureDefaults(false)
                .interactive());
        assertNotNull(handle);
        assertSame(handle, host.handle());
    }

    @Test
    void outputToolCallsInputRequestsErrorsAndHibernateUseTheSharedTranscriptVocabulary() throws Exception {
        List<TranscriptEvent> seen = new ArrayList<>();
        TurnApiHost host = new TurnApiHost((batch, from) -> seen.addAll(batch));
        FakeHandle handle = new FakeHandle();
        host.attach(handle);

        SwingUtilities.invokeAndWait(() -> {
            host.write(NaruLogMode.MODEL_RESPONSE, NMsg.ofC("hello"), 7L);
            host.reportToolCall(NaruToolCallEvent.result(7L,
                    new NaruToolCall("c1", "bash", Map.of("cmd", NElement.of("ls"))), "ok", 12));
            NaruPendingInput pending = new NaruPendingInput(7L, "req-1", "which one?");
            host.onEvent(new NaruTurnEvent(1, NaruTurnEvent.Kind.INPUT_REQUESTED, pending.toElement()));
            host.onEvent(new NaruTurnEvent(2, NaruTurnEvent.Kind.ERROR,
                    new NMsgSnapshot(NMsg.ofC("boom").asError()).toElement()));
            host.onEvent(new NaruTurnEvent(3, NaruTurnEvent.Kind.HIBERNATING, null));
            host.onEvent(new NaruTurnEvent(4, NaruTurnEvent.Kind.HIBERNATED, null));
            host.drainAllOnEdt();
        });

        TranscriptEvent.Chunk chunk = seen.stream()
                .filter(TranscriptEvent.Chunk.class::isInstance).map(TranscriptEvent.Chunk.class::cast)
                .filter(c -> c.text().equals("hello")).findFirst().orElse(null);
        assertNotNull(chunk, "delegated output is published: " + seen);
        assertEquals(NaruLogMode.MODEL_RESPONSE, chunk.mode());
        assertEquals(7L, chunk.taskId());
        assertTrue(seen.stream().anyMatch(e -> e instanceof TranscriptEvent.ToolCall tc
                && tc.call().callId().equals("c1") && tc.call().taskId() == 7L), "tool call is published");

        TranscriptEvent.InputRequested input = seen.stream()
                .filter(TranscriptEvent.InputRequested.class::isInstance)
                .map(TranscriptEvent.InputRequested.class::cast).findFirst().orElse(null);
        assertNotNull(input, "turn input request is published as the shared input event");
        NaruInputRequest request = input.request();
        assertEquals("req-1", request.requestId());
        assertEquals("which one?", request.prompt().toString());
        int before = handle.submitted.size();
        request.deliver("the second");
        request.deliver("duplicate");
        assertEquals(before + 1, handle.submitted.size(), "only the first answer is forwarded");
        NaruInput sent = handle.submitted.get(handle.submitted.size() - 1);
        assertEquals("the second", sent.text());
        assertEquals("req-1", sent.requestId());

        assertTrue(seen.stream().anyMatch(e -> e instanceof TranscriptEvent.Chunk c
                && c.error() && c.text().contains("boom")), "turn error is rendered as an error chunk");
        assertTrue(seen.stream().anyMatch(e -> e instanceof TranscriptEvent.Closed),
                "HIBERNATING closes the open block");
        assertTrue(seen.stream().noneMatch(e -> e instanceof TranscriptEvent.HostClosed),
                "a hibernated turn host stays open for the next submit");
    }

    @Test
    void submitDelegatesToTheAttachedHandle() {
        TurnApiHost host = new TurnApiHost();
        FakeHandle handle = new FakeHandle();
        host.attach(handle);
        host.submit("hello");
        assertEquals(1, handle.submitted.size());
        assertEquals("hello", handle.submitted.get(0).text());
        assertNotNull(host.submit(NaruInput.of("again")));
        assertEquals(2, handle.submitted.size());
    }

    private static final class FakeHandle implements NaruSessionHandle {
        final List<NaruInput> submitted = new ArrayList<>();
        private final AtomicInteger serial = new AtomicInteger();

        @Override
        public String id() {
            return "fake-turn-host";
        }

        @Override
        public NaruTurn submit(NaruInput input) {
            submitted.add(input);
            CompletableFuture<NaruTurnResult> result =
                    CompletableFuture.completedFuture(NaruTurnResult.completed(false));
            int n = serial.incrementAndGet();
            return new NaruTurn() {
                @Override
                public CompletableFuture<NaruTurnResult> result() {
                    return result;
                }

                @Override
                public void disconnect() {
                }
            };
        }

        @Override
        public void close() {
        }
    }
}
