package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.agent.NaruBusyPolicy;
import net.thevpc.naru.api.agent.NaruInput;
import net.thevpc.naru.api.agent.NaruInteraction;
import net.thevpc.naru.api.agent.NaruTurn;
import net.thevpc.naru.api.agent.NaruTurnEvent;
import net.thevpc.naru.api.agent.NaruTurnResult;
import net.thevpc.naru.api.agent.NaruTurnStatus;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.registry.NaruHibernationPolicy;
import net.thevpc.naru.api.registry.NaruTool;
import net.thevpc.naru.api.registry.NaruToolset;
import net.thevpc.naru.api.store.NaruSessionConflictException;
import net.thevpc.naru.api.store.NaruSessionData;
import net.thevpc.naru.api.store.NaruSessionScope;
import net.thevpc.naru.api.store.NaruSessionStore;
import net.thevpc.naru.api.store.NaruStoreConfig;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.registry.NaruRegistryImpl;
import net.thevpc.naru.impl.store.NaruFileSessionStore;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.text.NMsg;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Backend acceptance matrix: concurrency, multiple waiting tasks, pinning and events. */
public class NaruBackendAcceptanceTest {
    @BeforeAll
    static void require() {
        Nuts.require();
    }

    private static NaruWorkspace workspace() {
        NaruWorkspace ws = NaruWorkspace.of();
        NPath dir = NPath.ofTempFolder("naru-accept-" + System.nanoTime());
        dir.mkdirs();
        ws.projectDirectory(dir);
        return ws;
    }

    private static final NaruInteraction SILENT = new NaruInteraction() {
        @Override public void requestInput(net.thevpc.naru.api.agent.NaruInputRequest request) { }
    };

    @Test
    void multipleWaitingTasksCanBeAnsweredIndividually() {
        NaruWorkspace ws = workspace();
        NaruSessionImpl s = (NaruSessionImpl) ws.newSession()
                .sessionDir(ws.projectDirectory())
                .interaction(SILENT)
                .configureDefaults(false)
                .build();
        try {
            NaruTask one = s.newTask(NaruTaskSpec.of().name("one"));
            one.requestInput(NMsg.ofC("first?"));
            s.onInputRequested(one);
            NaruTask two = s.newTask(NaruTaskSpec.of().name("two"));
            two.requestInput(NMsg.ofC("second?"));
            s.onInputRequested(two);

            List<net.thevpc.naru.api.agent.NaruPendingInput> pending = s.pendingInputs();
            assertEquals(2, pending.size());
            String reqTwo = pending.stream().filter(p -> p.taskId() == two.id()).findFirst().get().requestId();
            assertTrue(s.deliverPendingInput(reqTwo, "answer-two", "key-two"));
            assertFalse(s.deliverPendingInput(reqTwo, "answer-two", "key-two"),
                    "one request can only be answered once");
            assertEquals(1, s.pendingInputs().size());
            assertEquals(one.id(), s.pendingInputs().get(0).taskId());
            assertTrue(((net.thevpc.naru.impl.engine.scheduler.NaruTaskImpl) two).hasInputKey("key-two"));
            assertFalse(((net.thevpc.naru.impl.engine.scheduler.NaruTaskImpl) two).hasInputKey("other-key"));
        } finally {
            s.stop();
        }
    }

    @Test
    void pinnedLiveToolsetsPreventHibernationWhileRestartableDoesNot() {
        NaruWorkspace ws = workspace();
        NaruSessionImpl s = (NaruSessionImpl) ws.newSession()
                .sessionDir(ws.projectDirectory())
                .interaction(SILENT)
                .configureDefaults(false)
                .build();
        try {
            NaruTask task = s.newTask(NaruTaskSpec.of().name("parked"));
            task.requestInput(NMsg.ofC("waiting?"));
            s.onInputRequested(task);
            assertTrue(s.isHibernateEligible());

            ReadOnlyToolset pinned = new ReadOnlyToolset("pinned", NaruHibernationPolicy.PINS, true);
            ((NaruRegistryImpl) s.registry()).registerToolset(pinned);
            assertFalse(s.isHibernateEligible(), "a pinned live resource must block hibernation");
            pinned.live = false;
            assertTrue(s.isHibernateEligible(), "releasing the pinned resource restores eligibility");

            ReadOnlyToolset restartable = new ReadOnlyToolset("restartable", NaruHibernationPolicy.RESTARTABLE, true);
            ((NaruRegistryImpl) s.registry()).registerToolset(restartable);
            assertTrue(s.isHibernateEligible(), "a restartable resource does not pin the active session");
        } finally {
            s.stop();
        }
    }

    @Test
    void resumedStartKeepsRestartableToolsetsLazyAndOpensOnFirstLookup() {
        NaruWorkspace ws = workspace();
        NaruSessionImpl s = (NaruSessionImpl) ws.newSession()
                .sessionDir(ws.projectDirectory())
                .interaction(SILENT)
                .configureDefaults(false)
                .build();
        try {
            NaruRegistryImpl reg = (NaruRegistryImpl) s.registry();
            ReadOnlyToolset pinned = new ReadOnlyToolset("pinned", NaruHibernationPolicy.PINS, false);
            ReadOnlyToolset restartable = new ReadOnlyToolset("restartable", NaruHibernationPolicy.RESTARTABLE, false);
            reg.registerToolset(pinned);
            reg.registerToolset(restartable);
            s.start();
            assertEquals(1, pinned.opens.get());
            assertEquals(1, restartable.opens.get());

            reg.closeToolsets();
            assertEquals(1, pinned.closes.get());
            assertEquals(1, restartable.closes.get());

            // wake path: pinned opens now, restartable stays asleep until a lookup needs it
            reg.resumeToolsets();
            assertEquals(2, pinned.opens.get());
            assertEquals(1, restartable.opens.get(),
                    "restartable toolset must not eagerly reconnect on wake");
            reg.tools();
            assertEquals(2, restartable.opens.get(),
                    "first tool lookup after wake reacquires restartable resources");
        } finally {
            s.stop();
        }
    }

    @Test
    void concurrentMetadataCompareAndSetNeverLosesAnUpdate() throws Exception {
        NPath dir = NPath.ofTempFolder("naru-accept-store-" + System.nanoTime());
        NaruSessionStore store = new NaruFileSessionStore(new NaruStoreConfig(dir,
                dir.resolve(".naru"), NaruSessionScope.PRIVATE));
        store.create(new NaruSessionData().uuid("s").name("initial"), NaruSessionScope.PRIVATE);
        int threads = 4;
        int perThread = 10;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Throwable> errors = new CopyOnWriteArrayList<>();
        AtomicInteger applied = new AtomicInteger();
        List<Thread> workers = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int worker = t;
            Thread th = new Thread(() -> {
                ready.countDown();
                try {
                    go.await(30, TimeUnit.SECONDS);
                    for (int i = 0; i < perThread; i++) {
                        while (true) {
                            NaruSessionData current = store.loadData("s", NaruSessionScope.PRIVATE).get();
                            NaruSessionData next = NaruSessionData.of(current.toElement());
                            next.name("w" + worker + "-" + i);
                            try {
                                store.compareAndSetData(next, NaruSessionScope.PRIVATE, current.version());
                                applied.incrementAndGet();
                                break;
                            } catch (NaruSessionConflictException retry) {
                                // another worker won this version: reload and try again
                            }
                        }
                    }
                } catch (Throwable e) {
                    errors.add(e);
                }
            }, "naru-cas-" + t);
            th.start();
            workers.add(th);
        }
        assertTrue(ready.await(30, TimeUnit.SECONDS));
        go.countDown();
        for (Thread th : workers) th.join(30_000);
        assertEquals(List.of(), errors, errors.toString());
        assertEquals(threads * perThread, applied.get());
        assertEquals(threads * perThread, store.loadData("s", NaruSessionScope.PRIVATE).get().version());
        store.close();
    }

    @Test
    @Timeout(120)
    void concurrentQueuedSubmitsAllCompleteWithoutLoss() throws Exception {
        NaruWorkspace ws = workspace();
        String id = "accept-concurrent-" + System.nanoTime();
        int turns = 4;
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        NaruSessionHandleTurnTest.CountingProvider.beforeChat = request -> {
            if (calls.incrementAndGet() == 1) {
                entered.countDown();
                try {
                    release.await(1, TimeUnit.MINUTES);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        try {
            List<NaruTurn> submitted = new CopyOnWriteArrayList<>();
            List<Throwable> errors = new CopyOnWriteArrayList<>();
            CountDownLatch doneSubmit = new CountDownLatch(turns);
            for (int i = 0; i < turns; i++) {
                int n = i;
                Thread th = new Thread(() -> {
                    try {
                        NaruTurn turn = ws.newSession().id(id).interactive()
                                .task(NaruTaskSpec.of().name("chat")
                                        .model(NaruSessionHandleTurnTest.CountingProvider.NAME + "/m"))
                                .interaction(new SimpleAnswer())
                                .hibernateAfter(Duration.ZERO)
                                .busy(NaruBusyPolicy.QUEUE)
                                .configureDefaults(false)
                                .buildHandle()
                                .submit(NaruInput.of("turn-" + n).idempotencyKey("key-" + n));
                        submitted.add(turn);
                    } catch (Throwable e) {
                        errors.add(e);
                    } finally {
                        doneSubmit.countDown();
                    }
                }, "submit-" + n);
                th.start();
            }
            assertTrue(entered.await(30, TimeUnit.SECONDS), "first turn never reached model");
            assertTrue(doneSubmit.await(30, TimeUnit.SECONDS));
            release.countDown();
            assertEquals(List.of(), errors, errors.toString());
            assertEquals(turns, submitted.size());
            List<NaruTurnResult> results = new ArrayList<>();
            for (NaruTurn t : submitted) {
                NaruTurnResult r = t.result().get(1, TimeUnit.MINUTES);
                assertNull(r.failure(), String.valueOf(r.failure()));
                results.add(r);
            }
            assertTrue(results.stream().anyMatch(r -> r.status() == NaruTurnStatus.HIBERNATED),
                    results.toString());
        } finally {
            NaruSessionHandleTurnTest.CountingProvider.beforeChat = null;
            release.countDown();
        }
    }

    @Test
    @Timeout(120)
    void listenerReceivesTurnEventsInStrictSequenceOrder() throws Exception {
        NaruWorkspace ws = workspace();
        String id = "accept-events-" + System.nanoTime();
        List<NaruTurnEvent> events = new CopyOnWriteArrayList<>();
        SimpleAnswer answer = new SimpleAnswer();
        NaruTurn turn = ws.newSession()
                .id(id)
                .interactive()
                .task(NaruTaskSpec.of().name("chat")
                        .model(NaruSessionHandleTurnTest.CountingProvider.NAME + "/m"))
                .interaction(answer)
                .hibernateAfter(Duration.ZERO)
                .configureDefaults(false)
                .listener(events::add)
                .buildHandle()
                .submit(NaruInput.of("events"));
        NaruTurnResult result = turn.result().get(1, TimeUnit.MINUTES);
        assertNull(result.failure());
        Thread.sleep(200);
        assertFalse(events.isEmpty(), "a turn publishes at least input/output events");
        long previous = 0;
        for (NaruTurnEvent e : events) {
            assertTrue(e.seq() > previous, "event sequence must be strictly increasing: " + events);
            previous = e.seq();
        }
    }

    private static final class SimpleAnswer implements NaruInteraction {
        @Override public void write(net.thevpc.naru.api.agent.NaruLogMode mode, NMsg message) { }
    }

    private static final class ReadOnlyToolset implements NaruToolset {
        final String id;
        final NaruHibernationPolicy policy;
        volatile boolean live;
        final AtomicInteger opens = new AtomicInteger();
        final AtomicInteger closes = new AtomicInteger();

        ReadOnlyToolset(String id, NaruHibernationPolicy policy, boolean live) {
            this.id = id;
            this.policy = policy;
            this.live = live;
        }

        @Override public String id() { return id; }

        @Override public List<NaruTool> tools() { return Collections.emptyList(); }

        @Override public void open(net.thevpc.naru.api.agent.NaruSession session) { opens.incrementAndGet(); }

        @Override public NaruHibernationPolicy hibernationPolicy() { return policy; }

        @Override public boolean hasLiveResource(net.thevpc.naru.api.agent.NaruSession session) { return live; }

        @Override public void close() { closes.incrementAndGet(); }
    }
}
