package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.agent.NaruInput;
import net.thevpc.naru.api.agent.NaruInputRequest;
import net.thevpc.naru.api.agent.NaruInteraction;
import net.thevpc.naru.api.agent.NaruLogMode;
import net.thevpc.naru.api.agent.NaruRole;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruSessionBusyException;
import net.thevpc.naru.api.agent.NaruBusyPolicy;
import net.thevpc.naru.api.agent.NaruTurnEventListener;
import net.thevpc.naru.api.agent.NaruTurnEvent;
import net.thevpc.naru.api.agent.NaruSessionHandle;
import net.thevpc.naru.api.agent.NaruTurn;
import net.thevpc.naru.api.agent.NaruTurnResult;
import net.thevpc.naru.api.agent.NaruTurnStatus;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruCachingMode;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.model.NaruModelCapabilities;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelProtocol;
import net.thevpc.naru.api.model.NaruModelProvider;
import net.thevpc.naru.api.model.NaruModelRequest;
import net.thevpc.naru.api.model.NaruResponse;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.util.NOptional;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A backend handle runs one turn per submit and hibernates the session between turns.
 *
 * <p>Pins the round trip that did not work end to end: every turn failed on a wait without the
 * monitor, the first turn's input was dropped when the task parked before the input reached it,
 * an interactive handle never parked at all, a rehydrated session was never started, and a
 * reloaded task forgot the model it was spawned with.
 */
public class NaruSessionHandleTurnTest {

    @BeforeAll
    public static void setUpWorkspace() {
        Nuts.require();
    }

    @Test
    @Timeout(600)
    public void aConversationSurvivesHibernationBetweenTurns() throws Exception {
        NaruWorkspace ws = workspace();
        String id = "conv-" + UUID.randomUUID();

        Turn first = turn(ws, id, "hello");
        assertNull(first.result.failure());
        assertEquals(NaruTurnStatus.HIBERNATED, first.result.status());
        assertEquals("user turns seen: 1", first.answer.text());

        // a fresh handle: nothing is in memory, the session comes back from the store
        Turn second = turn(ws, id, "again");
        assertNull(second.result.failure());
        assertEquals(NaruTurnStatus.HIBERNATED, second.result.status());
        assertEquals("user turns seen: 2", second.answer.text());
    }

    /**
     * A message submitted while the session is about to hibernate belongs to the conversation.
     * The idle check that decides to hibernate runs outside the lock {@code submit} takes, so
     * a submit could land after it: the session then hibernated with that input in flight, and
     * the turn failed or the text was dropped. The hook holds the worker in that window.
     */
    @Test
    @Timeout(600)
    public void aMessageSubmittedAsTheSessionHibernatesIsNotLost() throws Exception {
        NaruWorkspace ws = workspace();
        String id = "conv-" + UUID.randomUUID();
        CountDownLatch inWindow = new CountDownLatch(1);
        CountDownLatch submitted = new CountDownLatch(1);
        AtomicBoolean once = new AtomicBoolean();
        NaruSessionHandleImpl.beforeHibernate = () -> {
            if (once.compareAndSet(false, true)) {
                inWindow.countDown();
                try {
                    submitted.await(1, TimeUnit.MINUTES);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        try {
            NaruTurn first = handle(ws, id, new Answer()).submit(NaruInput.of("hello"));
            Assertions.assertTrue(inWindow.await(1, TimeUnit.MINUTES), "the first turn never got idle");
            NaruTurn second = handle(ws, id, new Answer()).submit(NaruInput.of("again"));
            submitted.countDown();

            NaruTurnResult r1 = first.result().get(5, TimeUnit.MINUTES);
            NaruTurnResult r2 = second.result().get(5, TimeUnit.MINUTES);
            assertNull(r1.failure());
            assertNull(r2.failure());
            assertEquals(NaruTurnStatus.HIBERNATED, r2.status());
        } finally {
            NaruSessionHandleImpl.beforeHibernate = null;
        }

        // "again" reached the conversation: the next turn is the third user message
        assertEquals("user turns seen: 3", turn(ws, id, "and again").answer.text());
    }

    /**
     * A session being saved for hibernation is not busy: its turn is over. A message that
     * arrives during the save used to get NaruSessionBusyException whatever the busy policy;
     * it now waits for the save and is served from the session the store holds. The hook
     * keeps the save open until the submitting thread is parked waiting on it.
     */
    @Test
    @Timeout(600)
    public void aMessageArrivingDuringTheSaveWaitsAndIsServed() throws Exception {
        NaruWorkspace ws = workspace();
        String id = "conv-" + UUID.randomUUID();
        CountDownLatch saving = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean once = new AtomicBoolean();
        NaruSessionHandleImpl.whileHibernating = () -> {
            if (once.compareAndSet(false, true)) {
                saving.countDown();
                try {
                    release.await(1, TimeUnit.MINUTES);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        try {
            NaruTurn first = handle(ws, id, new Answer()).submit(NaruInput.of("hello"));
            Assertions.assertTrue(saving.await(1, TimeUnit.MINUTES), "the first turn never hibernated");

            Answer answer = new Answer();
            AtomicReference<Object> outcome = new AtomicReference<>();
            Thread submitter = new Thread(() -> {
                try {
                    outcome.set(handle(ws, id, answer).submit(NaruInput.of("again")).result().get(5, TimeUnit.MINUTES));
                } catch (Throwable e) {
                    outcome.set(e);
                }
            });
            submitter.start();
            // parked on the save means it is waiting; finished means it was turned away
            long until = System.nanoTime() + TimeUnit.MINUTES.toNanos(1);
            while (submitter.getState() != Thread.State.TIMED_WAITING
                    && submitter.getState() != Thread.State.TERMINATED && System.nanoTime() < until) {
                Thread.sleep(5);
            }
            release.countDown();
            submitter.join(TimeUnit.MINUTES.toMillis(5));

            assertNull(first.result().get(5, TimeUnit.MINUTES).failure());
            Assertions.assertInstanceOf(NaruTurnResult.class, outcome.get(), () -> "the submit failed: " + outcome.get());
            NaruTurnResult second = (NaruTurnResult) outcome.get();
            assertNull(second.failure());
            assertEquals(NaruTurnStatus.HIBERNATED, second.status());
            assertEquals("user turns seen: 2", answer.text());
        } finally {
            NaruSessionHandleImpl.whileHibernating = null;
            release.countDown();
        }
    }

    // ── turn concurrency semantics ────────────────────────────────────────────────

    private static NaruSessionHandle handleWithPolicy(NaruWorkspace ws, String id, Answer answer,
                                                      Duration grace, NaruBusyPolicy policy,
                                                      NaruTurnEventListener listener) {
        return ws.newSession()
                .id(id)
                .interactive()
                .task(NaruTaskSpec.of().name("chat").model(CountingProvider.NAME + "/m"))
                .interaction(answer)
                .hibernateAfter(grace)
                .busy(policy)
                .listener(listener)
                .buildHandle();
    }

    @Test
    @Timeout(120)
    public void idempotentRetryReturnsOriginalOutcomeWithoutRunningAgain() throws Exception {
        NaruWorkspace ws = workspace();
        String id = "idem-" + UUID.randomUUID();
        NaruInput input = NaruInput.of("hello").idempotencyKey("turn-key-1");
        Answer firstAnswer = new Answer();
        NaruTurnResult first = handle(ws, id, firstAnswer).submit(input).result().get(1, TimeUnit.MINUTES);
        assertNull(first.failure());
        assertEquals(NaruTurnStatus.HIBERNATED, first.status());
        assertEquals("user turns seen: 1", firstAnswer.text());

        // same key, fresh handle and fresh session activation from the store: must return the
        // original outcome and must not call the model again or echo output to the new interaction
        Answer retryAnswer = new Answer();
        NaruTurnResult retry = handle(ws, id, retryAnswer).submit(input).result().get(1, TimeUnit.MINUTES);
        assertEquals(first.status(), retry.status());
        assertEquals(first.pendingInputs(), retry.pendingInputs());
        assertNull(retry.failure());
        assertEquals("", retryAnswer.text(), "an idempotent retry runs no model and writes no answer");

        Answer nextAnswer = new Answer();
        NaruTurnResult next = handle(ws, id, nextAnswer).submit(NaruInput.of("next")).result().get(1, TimeUnit.MINUTES);
        assertNull(next.failure());
        assertEquals("user turns seen: 2", nextAnswer.text(),
                "the first keyed input was delivered exactly once and the retry did not append history");
    }

    @Test
    @Timeout(120)
    public void queuedTurnWaitsForFirstTurnAndKeepsEachOutputOnItsOwnInteraction() throws Exception {
        NaruWorkspace ws = workspace();
        String id = "queue-" + UUID.randomUUID();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean block = new AtomicBoolean(true);
        CountingProvider.beforeChat = request -> {
            if (block.compareAndSet(true, false)) {
                entered.countDown();
                try {
                    release.await(1, TimeUnit.MINUTES);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        try {
            Answer a1 = new Answer();
            NaruTurn first = handleWithPolicy(ws, id, a1, Duration.ZERO, NaruBusyPolicy.QUEUE, null)
                    .submit(NaruInput.of("one"));
            assertTrue(entered.await(30, TimeUnit.SECONDS), "first turn never reached the model");
            Answer a2 = new Answer();
            NaruTurn second = handleWithPolicy(ws, id, a2, Duration.ZERO, NaruBusyPolicy.QUEUE, null)
                    .submit(NaruInput.of("two"));
            Assertions.assertFalse(second.result().isDone(), "the queued turn must wait for the first");
            release.countDown();
            NaruTurnResult r1 = first.result().get(1, TimeUnit.MINUTES);
            NaruTurnResult r2 = second.result().get(1, TimeUnit.MINUTES);
            assertNull(r1.failure());
            assertNull(r2.failure());
            assertEquals(NaruTurnStatus.AWAITING_INPUT, r1.status(),
                    "the first turn completes before the queued one starts");
            assertEquals(NaruTurnStatus.HIBERNATED, r2.status());
            assertEquals("user turns seen: 1", a1.text());
            assertEquals("user turns seen: 2", a2.text());
        } finally {
            CountingProvider.beforeChat = null;
            release.countDown();
        }
    }

    @Test
    @Timeout(120)
    public void interruptBusyPolicyCancelsRunningTurnAndReportsInterrupted() throws Exception {
        NaruWorkspace ws = workspace();
        String id = "interrupt-" + UUID.randomUUID();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean block = new AtomicBoolean(true);
        CountingProvider.beforeChat = request -> {
            if (block.compareAndSet(true, false)) {
                entered.countDown();
                try {
                    release.await(1, TimeUnit.MINUTES);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        try {
            Answer a1 = new Answer();
            NaruTurn first = handleWithPolicy(ws, id, a1, Duration.ZERO, NaruBusyPolicy.INTERRUPT, null)
                    .submit(NaruInput.of("long"));
            assertTrue(entered.await(30, TimeUnit.SECONDS), "first turn never reached the model");
            Answer a2 = new Answer();
            assertThrows(NaruSessionBusyException.class, () ->
                    handleWithPolicy(ws, id, a2, Duration.ZERO, NaruBusyPolicy.INTERRUPT, null)
                            .submit(NaruInput.of("new")));
            NaruTurnResult r1 = first.result().get(30, TimeUnit.SECONDS);
            assertEquals(NaruTurnStatus.INTERRUPTED, r1.status());
            assertNull(r1.failure());
        } finally {
            CountingProvider.beforeChat = null;
            release.countDown();
        }
    }

    @Test
    @Timeout(120)
    public void cancelRequestsInterruptionAndReportsInterrupted() throws Exception {
        NaruWorkspace ws = workspace();
        String id = "cancel-" + UUID.randomUUID();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean block = new AtomicBoolean(true);
        CountingProvider.beforeChat = request -> {
            if (block.compareAndSet(true, false)) {
                entered.countDown();
                try {
                    release.await(1, TimeUnit.MINUTES);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        try {
            Answer a1 = new Answer();
            NaruTurn turn = handleWithPolicy(ws, id, a1, Duration.ZERO, NaruBusyPolicy.QUEUE, null)
                    .submit(NaruInput.of("long"));
            assertTrue(entered.await(30, TimeUnit.SECONDS), "turn never reached the model");
            assertTrue(turn.cancel(), "the active turn reports that cancellation was requested");
            NaruTurnResult r = turn.result().get(30, TimeUnit.SECONDS);
            assertEquals(NaruTurnStatus.INTERRUPTED, r.status());
            assertNull(r.failure());
            assertTrue(!turn.cancel(), "cancelling a finished turn is a no-op");
        } finally {
            CountingProvider.beforeChat = null;
            release.countDown();
        }
    }

    @Test
    @Timeout(120)
    public void disconnectDetachesEventsButTurnStillPersists() throws Exception {
        NaruWorkspace ws = workspace();
        String id = "disconnect-" + UUID.randomUUID();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean block = new AtomicBoolean(true);
        CountingProvider.beforeChat = request -> {
            if (block.compareAndSet(true, false)) {
                entered.countDown();
                try {
                    release.await(1, TimeUnit.MINUTES);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        try {
            List<NaruTurnEvent> events = new java.util.concurrent.CopyOnWriteArrayList<>();
            Answer a1 = new Answer();
            NaruTurn turn = handleWithPolicy(ws, id, a1, Duration.ZERO, NaruBusyPolicy.QUEUE,
                    events::add).submit(NaruInput.of("hello"));
            assertTrue(entered.await(30, TimeUnit.SECONDS), "turn never reached the model");
            turn.disconnect();
            int afterDisconnect = events.size();
            release.countDown();
            NaruTurnResult result = turn.result().get(1, TimeUnit.MINUTES);
            assertNull(result.failure());
            assertEquals(NaruTurnStatus.HIBERNATED, result.status());
            Thread.sleep(100);
            assertEquals(afterDisconnect, events.size(),
                    "no listener event may arrive after disconnect");
            Answer a2 = new Answer();
            NaruTurnResult next = handle(ws, id, a2).submit(NaruInput.of("again"))
                    .result().get(1, TimeUnit.MINUTES);
            assertNull(next.failure());
            assertEquals("user turns seen: 2", a2.text(), "the disconnected turn still persisted its history");
        } finally {
            CountingProvider.beforeChat = null;
            release.countDown();
        }
    }

    // ── pooled: the session stays loaded between turns ────────────────────────────

    private static NaruSessionHandle pooled(NaruWorkspace ws, String id, Answer answer, Duration grace, int maxLive) {
        return ws.newSession()
                .id(id)
                .interactive()
                .task(NaruTaskSpec.of().name("chat").model(CountingProvider.NAME + "/m"))
                .interaction(answer)
                .hibernateAfter(grace)
                .maxLiveSessions(maxLive)
                .buildHandle();
    }

    private static NaruTurnResult pooledTurn(NaruWorkspace ws, String id, Answer answer, Duration grace, int maxLive,
                                             String text) throws Exception {
        return pooled(ws, id, answer, grace, maxLive).submit(NaruInput.of(text)).result().get(1, TimeUnit.MINUTES);
    }

    private static void awaitUnloaded(String id) throws InterruptedException {
        // The eviction test uses a 30-second keep-alive; waiting exactly as long
        // as the timer races it under load. Leave headroom for the scheduler.
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        while (NaruSessionHandleImpl.isLive(id) && System.nanoTime() < until) {
            Thread.sleep(10);
        }
        Assertions.assertFalse(NaruSessionHandleImpl.isLive(id), "the session should have been unloaded");
    }

    /**
     * With a keep-alive, a turn is answered as soon as the session settles: it used to complete
     * only at hibernation, so every reply waited out the whole keep-alive.
     */
    @Test
    @Timeout(120)
    public void aPooledTurnIsAnsweredAtOnceAndTheSessionStaysWarm() throws Exception {
        NaruWorkspace ws = workspace();
        String id = "conv-" + UUID.randomUUID();
        Duration keepAlive = Duration.ofSeconds(30);

        Answer first = new Answer();
        long t0 = System.nanoTime();
        NaruTurnResult r1 = pooledTurn(ws, id, first, keepAlive, 100, "hello");
        Assertions.assertTrue(System.nanoTime() - t0 < TimeUnit.SECONDS.toNanos(10),
                "the reply must not wait for the keep-alive");
        assertNull(r1.failure());
        assertEquals(NaruTurnStatus.AWAITING_INPUT, r1.status());
        assertEquals("user turns seen: 1", first.text());
        Assertions.assertTrue(NaruSessionHandleImpl.isLive(id), "the session stays loaded");
        Assertions.assertTrue(ws.projectDirectory().resolve(".naru/local/sessions").resolve(id)
                        .resolve("session.tson").isRegularFile(),
                "an answered turn is in the store, not only in memory");

        // the warm session answers, and to this request's own interaction, not the first one's
        Answer second = new Answer();
        NaruTurnResult r2 = pooledTurn(ws, id, second, keepAlive, 100, "again");
        assertNull(r2.failure());
        assertEquals(NaruTurnStatus.AWAITING_INPUT, r2.status());
        assertEquals("user turns seen: 2", second.text());
        assertEquals("user turns seen: 1", first.text(), "an earlier request's output is not written to again");
    }

    @Test
    @Timeout(120)
    public void aPooledSessionHibernatesWhenItsKeepAliveRunsOut() throws Exception {
        NaruWorkspace ws = workspace();
        String id = "conv-" + UUID.randomUUID();
        Duration keepAlive = Duration.ofMillis(200);
        assertEquals(NaruTurnStatus.AWAITING_INPUT, pooledTurn(ws, id, new Answer(), keepAlive, 100, "hello").status());
        awaitUnloaded(id);

        Answer answer = new Answer();
        NaruTurnResult r2 = pooledTurn(ws, id, answer, keepAlive, 100, "again");
        assertNull(r2.failure());
        assertEquals("user turns seen: 2", answer.text(), "the conversation comes back from the store");
    }

    /** A full pool makes room by hibernating its least recently used idle session. */
    @Test
    @Timeout(120)
    public void aFullPoolEvictsItsLeastRecentlyUsedSession() throws Exception {
        NaruWorkspace ws = workspace();
        String a = "conv-a-" + UUID.randomUUID();
        String b = "conv-b-" + UUID.randomUUID();
        Duration keepAlive = Duration.ofSeconds(30);
        assertEquals(NaruTurnStatus.AWAITING_INPUT, pooledTurn(ws, a, new Answer(), keepAlive, 1, "hello").status());

        assertEquals(NaruTurnStatus.AWAITING_INPUT, pooledTurn(ws, b, new Answer(), keepAlive, 1, "hi").status());
        awaitUnloaded(a);

        Answer answer = new Answer();
        NaruTurnResult again = pooledTurn(ws, a, answer, keepAlive, 1, "again");
        assertNull(again.failure());
        assertEquals("user turns seen: 2", answer.text(), "an evicted conversation keeps its history");
    }

    private static NaruWorkspace workspace() {
        NaruWorkspace ws = NaruWorkspace.of();
        NPath dir = NPath.ofTempFolder("naru-handle-turn-" + System.nanoTime());
        dir.mkdirs();
        ws.projectDirectory(dir);
        return ws;
    }

    private record Turn(NaruTurnResult result, Answer answer) {
    }

    private static NaruSessionHandle handle(NaruWorkspace ws, String id, Answer answer) {
        return ws.newSession()
                .id(id)
                .interactive()
                .task(NaruTaskSpec.of().name("chat").model(CountingProvider.NAME + "/m"))
                .interaction(answer)
                .hibernateAfter(Duration.ZERO)
                .buildHandle();
    }

    private static Turn turn(NaruWorkspace ws, String id, String text) throws Exception {
        Answer answer = new Answer();
        NaruTurnResult result = handle(ws, id, answer)
                .submit(NaruInput.of(text))
                .result().get(5, TimeUnit.MINUTES);
        return new Turn(result, answer);
    }

    private static final class Answer implements NaruInteraction {
        private final StringBuilder text = new StringBuilder();

        @Override
        public void open(NaruSession session) {
        }

        @Override
        public void requestInput(NaruInputRequest request) {
        }

        @Override
        public synchronized void write(NaruLogMode mode, NMsg message) {
            if (mode == NaruLogMode.MODEL_RESPONSE) {
                text.append(message);
            }
        }

        @Override
        public synchronized void writeStream(NaruLogMode mode, NMsg fragment, boolean end) {
            if (mode == NaruLogMode.MODEL_RESPONSE) {
                text.append(fragment);
            }
        }

        @Override
        public void close() {
        }

        synchronized String text() {
            return text.toString().strip();
        }
    }

    /**
     * Answers with how many user messages the request carries, so the second turn proves the
     * first one's history was restored. Found through META-INF/services because the handle
     * builds its session itself.
     */
    public static final class CountingProvider implements NaruModelProvider {
        static final String NAME = "handle-turn-fake";

        static volatile java.util.function.Consumer<NaruModelRequest> beforeChat;

        private final NaruModelProtocol protocol = new NaruModelProtocol() {
            @Override
            public NaruResponse chat(NaruModelRequest request, NaruModelContext context) {
                java.util.function.Consumer<NaruModelRequest> hook = beforeChat;
                if (hook != null) hook.accept(request);
                long users = request.messages().stream().filter(m -> m.getRole() == NaruRole.user).count();
                return new NaruResponse(NaruMessage.assistant("user turns seen: " + users), true);
            }

            @Override
            public String providerName() {
                return NAME;
            }

            @Override
            public NaruModelCapabilities getCapabilities() {
                return new NaruModelCapabilities() {
                    @Override
                    public long contextLength() {
                        return 4096;
                    }

                    @Override
                    public boolean isVision() {
                        return false;
                    }

                    @Override
                    public boolean isTools() {
                        return false;
                    }

                    @Override
                    public boolean isThinking() {
                        return false;
                    }

                    @Override
                    public boolean isEmbedding() {
                        return false;
                    }

                    @Override
                    public boolean isTextOnly() {
                        return true;
                    }

                    @Override
                    public boolean isStreaming() {
                        return false;
                    }

                    @Override
                    public NaruCachingMode cachingMode() {
                        return NaruCachingMode.NONE;
                    }

                    @Override
                    public Set<String> keys() {
                        return Set.of();
                    }

                    @Override
                    public NElement toElement() {
                        return NElement.ofTupleBuilder("Capabilities").build();
                    }
                };
            }
        };

        @Override
        public NOptional<NaruModelProtocol> getProtocol(NaruModelConfig model, NaruModelContext context) {
            return NOptional.of(protocol);
        }

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public NOptional<String> apiKey(NaruModelContext context) {
            return NOptional.ofEmpty();
        }

        @Override
        public List<String> findModelIds(NaruModelContext context) {
            return List.of("m");
        }

        @Override
        public void setParam(String name, String value) {
        }

        @Override
        public NOptional<String> getParam(String name) {
            return NOptional.ofEmpty();
        }

        @Override
        public Set<String> getParamNames() {
            return Set.of();
        }

        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        public void setEnabled(boolean enabled) {
        }
    }
}
