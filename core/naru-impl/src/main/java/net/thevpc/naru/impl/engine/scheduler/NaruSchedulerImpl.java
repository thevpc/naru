package net.thevpc.naru.impl.engine.scheduler;

import net.thevpc.naru.api.agent.NaruLogMode;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.routine.NaruTaskFrame;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.scheduler.NaruTaskSchedulerView;
import net.thevpc.naru.api.scheduler.*;
import net.thevpc.naru.api.stmt.NaruStatement;
import net.thevpc.naru.impl.engine.NaruSessionImpl;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.time.NDuration;
import net.thevpc.nuts.util.NCancelException;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

public class NaruSchedulerImpl implements NaruScheduler {

    // -------------------------------------------------------------------------
    // Fields
    // -------------------------------------------------------------------------

    private final NaruSession session;

    // ready queues
    private final BlockingQueue<NaruTask> readyQueue;

    // counts workers currently inside the worker loop (including ones parked on
    // the hold below); reported by activeCount(), never used to decide when the
    // world may stop
    private final AtomicInteger activeWorkers;

    // counts workers that are actually executing a task tick right now. This is
    // the only number hold() waits on.
    private final AtomicInteger tickingWorkers;

    /**
     * Guards {@link #held} and {@link #tickingWorkers}; {@link #hold()} waits here
     * until every tick has ended, {@link #resume()} wakes it.
     * <p>
     * A lock rather than a semaphore-permit gate, because the old gate had to be
     * drained and refilled by hand and every accounting slip on it ended with
     * workers parked forever.
     */
    private final Object holdLock = new Object();

    /** True for a worker thread while it is executing a tick. */
    private final ThreadLocal<Boolean> inTick = ThreadLocal.withInitial(() -> false);

    // lifecycle
    private final boolean stopped;
    private volatile boolean shutdownRequested;

    private final Map<Integer, ThreadInfo> workerThreadInfos = new ConcurrentHashMap<>();
    private volatile boolean runningRetention;
    private volatile boolean runningBlockedDrain;
    private volatile NaruSchedulerStatus schedulerStatus;
    private volatile boolean held;
    /** Wakes tasks that are sleeping; created lazily and owned by this scheduler. */
    private ScheduledExecutorService sleepScheduler;

    // thread that currently owns the stopped world (guarded by holdLock). The
    // stop-the-world executor is a cached pool, so two actions could otherwise
    // both see !held and run their hold/call/resume sequence concurrently.
    private Thread worldOwner;

    // -------------------------------------------------------------------------
    // Constructor
    // -------------------------------------------------------------------------

    public NaruSchedulerImpl(NaruSession session) {
        this.session = session;
        this.readyQueue = new LinkedBlockingQueue<>();
        this.activeWorkers = new AtomicInteger(0);
        this.tickingWorkers = new AtomicInteger(0);
        this.stopped = false;
        this.shutdownRequested = false;
        this.schedulerStatus = NaruSchedulerStatus.IDLE;
    }

    // -------------------------------------------------------------------------
    // Lifecycle
    // -------------------------------------------------------------------------

    private static class ThreadInfo {
        int index;
        boolean stopped;
        Thread thread;

        public ThreadInfo(int index) {
            this.index = index;
        }
    }

    @Override
    public void start() {
        schedulerStatus = NaruSchedulerStatus.RUNNING;
        ensureSleepScheduler();
        _ensureThreads();
    }

    private synchronized ScheduledExecutorService ensureSleepScheduler() {
        if (sleepScheduler == null || sleepScheduler.isShutdown()) {
            sleepScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "naru-session[" + System.identityHashCode(session) + "]-sleep");
                t.setDaemon(true);
                return t;
            });
        }
        return sleepScheduler;
    }

    /**
     * Park a running task until {@code duration} elapses without holding a worker
     * thread. The task is marked {@link NaruTaskStatus#BLOCKED_ON_EVENT}: it is
     * waiting, its tick has ended, and a stop-the-world save/hibernate is not
     * blocked by a mere sleep. The timer re-queues it unless it was killed or the
     * session began shutting down.
     */
    public void sleep(NaruTask task, NDuration duration) {
        if (task == null) {
            return;
        }
        long millis = duration == null ? 0L : Math.max(0L, duration.toMillis());
        if (millis <= 0L) {
            return;
        }
        NaruTaskStatus current = task.status();
        if (current != NaruTaskStatus.READY && current != NaruTaskStatus.RUNNING) {
            return;
        }
        ((NaruTaskSchedulerView) task).status(NaruTaskStatus.BLOCKED_ON_EVENT);
        try {
            ensureSleepScheduler().schedule(() -> wakeFromSleep(task), millis, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ex) {
            // scheduler shut down between the status change and scheduling
            if (task.status() == NaruTaskStatus.BLOCKED_ON_EVENT) {
                ((NaruTaskSchedulerView) task).status(NaruTaskStatus.READY);
                if (!task.isHeld()) {
                    enqueue(task);
                }
            }
        }
    }

    private void wakeFromSleep(NaruTask task) {
        if (shutdownRequested || stopped) {
            return;
        }
        if (task.status() != NaruTaskStatus.BLOCKED_ON_EVENT) {
            return;
        }
        ((NaruTaskSchedulerView) task).status(NaruTaskStatus.READY);
        if (!task.isHeld()) {
            enqueue(task);
        }
    }

    private synchronized void _ensureThreads() {
        int schedulerThreadCount = ((NaruSessionImpl) session).getSchedulerThreadCount();
        for (int i = 0; i < schedulerThreadCount; i++) {
            int idx = i + 1;
            ThreadInfo ti = workerThreadInfos.get(idx);
            if (ti == null) {
                ti = new ThreadInfo(idx);
                ThreadInfo finalTi = ti;
                // virtual: a worker spends most of its life blocked on a model call, and a
                // platform thread per live session put a thousand OS threads in a 500-user server
                Thread t = Thread.ofVirtual()
                        .name("naru-session[" + System.identityHashCode(session) + "]-worker-" + i)
                        .unstarted(() -> workerLoop(finalTi));
                ti.thread = t;
                workerThreadInfos.put(idx, ti);
                t.start();
            }
        }
        for (ThreadInfo ti : getThreadInfos()) {
            if (ti.index <= 0 || ti.index > schedulerThreadCount) {
                ti.stopped = true;

            }
        }
    }

    public void reloadState() {
        if (schedulerStatus == NaruSchedulerStatus.RUNNING) {
            _ensureThreads();
        }
    }

    private ArrayList<ThreadInfo> getThreadInfos() {
        return new ArrayList<>(workerThreadInfos.values());
    }


    @Override
    public void awaitTermination() {
        runRetention();
        runBlockedDrain();
        for (ThreadInfo t : getThreadInfos()) {
            try {
                t.thread.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    @Override
    public void awaitTermination(long timeout) {
        long now = System.currentTimeMillis();
        long remain = timeout;
        for (ThreadInfo t : getThreadInfos()) {
            try {
                t.thread.join(remain);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            remain -= System.currentTimeMillis() - now;
            if (remain <= 0) {
                break;
            }
        }
    }

    @Override
    public void shutdown() {
        shutdownRequested = true;
        schedulerStatus = NaruSchedulerStatus.STOPPING;
        synchronized (this) {
            if (sleepScheduler != null) {
                sleepScheduler.shutdownNow();
                sleepScheduler = null;
            }
        }
        // unblock idle workers so they see shutdownRequested and exit
        int schedulerThreadCount = ((NaruSessionImpl) session).getSchedulerThreadCount();
        for (int i = 0; i < schedulerThreadCount; i++) {
            readyQueue.offer(NaruPoisonTask.INSTANCE);
        }
    }

    // -------------------------------------------------------------------------
    // Scheduler-level hold
    // -------------------------------------------------------------------------

    @Override
    public void hold() {
        boolean interrupted = false;
        synchronized (holdLock) {
            // only one stop-the-world at a time. Waits here are uninterruptible: a
            // thread must never start its action without having taken the world.
            while (worldOwner != null && worldOwner != Thread.currentThread()) {
                try {
                    holdLock.wait();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (!held) {
                worldOwner = Thread.currentThread();
                session.log(NaruLogMode.SCHEDULER, NMsg.ofC(">> HOLD"));
                held = true;
                // wait until every worker has finished the tick it is in. Workers that are
                // parked waiting for this very stop-the-world, or that have not started a
                // tick yet, are deliberately not counted: waiting for those is a wait on
                // ourselves, and it is what used to wedge save/load/restore.
                while (tickingWorkers.get() > 0) {
                    try {
                        holdLock.wait();
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void resume() {
        synchronized (holdLock) {
            if (!held) {
                return;
            }
            session.log(NaruLogMode.SCHEDULER, NMsg.ofC(">> UNHOLD"));
            held = false;
            worldOwner = null;
            holdLock.notifyAll();
        }
    }

    /**
     * Waits out a stop-the-world. Called by a worker before it starts a tick.
     */
    private void awaitHold() throws InterruptedException {
        synchronized (holdLock) {
            while (held) {
                holdLock.wait();
            }
        }
    }

    /**
     * Announces that this thread is about to execute a task tick, waiting first if
     * the world is currently stopped. Everything between this and {@link #endTick()}
     * is the part a stop-the-world waits for.
     */
    private void beginTick() throws InterruptedException {
        synchronized (holdLock) {
            while (held) {
                holdLock.wait();
            }
            tickingWorkers.incrementAndGet();
            inTick.set(true);
        }
    }

    private void endTick() {
        synchronized (holdLock) {
            if (Boolean.TRUE.equals(inTick.get())) {
                inTick.set(false);
                tickingWorkers.decrementAndGet();
                holdLock.notifyAll();
            }
        }
    }

    /**
     * Steps this thread out of its tick so a stop-the-world issued from inside that
     * tick can complete. The tick is resumed by {@link #unparkAfterStopTheWorld(boolean)}
     * once the action it is waiting on has run.
     *
     * @return this thread was ticking, and so must be put back
     */
    public boolean parkForStopTheWorld() {
        synchronized (holdLock) {
            if (!Boolean.TRUE.equals(inTick.get())) {
                return false;
            }
            inTick.set(false);
            tickingWorkers.decrementAndGet();
            holdLock.notifyAll();
            return true;
        }
    }

    /** Re-enters the tick left by {@link #parkForStopTheWorld()}. */
    public void unparkAfterStopTheWorld(boolean wasTicking) {
        if (!wasTicking) {
            return;
        }
        try {
            beginTick();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // -------------------------------------------------------------------------
    // Task-level control
    // -------------------------------------------------------------------------

    public void onUnhold(long tid) {
        NaruTask task = session.findTask(tid).orNull();
        if (task == null) return;
        switch (task.status()) {
            case READY: {
                // transition to READY and enqueue
                ((NaruTaskSchedulerView) task).status(NaruTaskStatus.READY);
                enqueue(task);
                break;
            }
            case BLOCKED_ON_INPUT:
            case BLOCKED_ON_EVENT: {
                // can't resume a blocked task — it must be unblocked
                // by its blocking condition (input arrives, event fires, child completes)
                // just clear the held flag, which we already did above
                break;
            }
            case RUNNING: {
                // already running — nothing to do
                break;
            }
            case DONE:
            case FAILED:
            case KILLED: {
                // terminal — cannot resume
                break;
            }
        }
    }

    public boolean isHeld() {
        return held;
    }

    public void onTerminated(long tid) {
        NaruTask task = session.findTask(tid).orNull();
        if (task == null) return;
        readyQueue.remove(task);
    }

    @Override
    public void tick(long tid) {
        NaruTask task = session.findTask(tid).orNull();
        if (task == null) return;
        //manual tick only works in help mode
        if (!task.isHeld() && !isHeld()) {
            return;
        }
        tick(task);
    }

    private void tick(NaruTask task) {
        // force one tick on calling thread — only when task is held
        if (task == null) return;
        if (stopped || shutdownRequested) {
            return;
        }
        drainInbox(task);
        NaruTaskStatus os = task.status();
        NaruTaskSchedulerView taskv = (NaruTaskSchedulerView) task;
        try {
            taskv.status(NaruTaskStatus.RUNNING);
            try {
                task.tick();
            } catch (NCancelException exit) {
                task.kill();
            } catch (Exception error) {
                task.addHistory(NaruMessage.engine(NMsg.ofC("[%s] Task failed: %s", task.id(), error).asError()));
                if (task.taskMode() == NaruTaskMode.INTERACTIVE){
                    task.addHistory(NaruMessage.engine(NMsg.ofC("[%s] Task failed: %s", task.id(), error).asError()));
                } else {
                    // Non-interactive failures were silent before killing: most
                    // console sinks filter SCHEDULER mode, so a batch script that
                    // died looked like a spur-of-the-moment KILLED. Surface the
                    // root cause at a visible mode before killing the task.
                    task.addHistory(NaruMessage.engine(NMsg.ofC("[%s] Task killed by an error: %s", task.id(), error).asError()));
                    task.kill();
                }
            }
        } finally {
            NaruTaskStatus ns = task.status();
            if (ns == NaruTaskStatus.RUNNING) {
                taskv.status(os);
            }
        }
        requeue(task);
    }

    // -------------------------------------------------------------------------
    // Step operations
    // -------------------------------------------------------------------------

    @Override
    public void stepAny() {
        // release one permit on first ready task found
        NaruTask task = peekReady();
        if (task != null) {
            task.releaseStepPermit();
        }
    }

    @Override
    public void step(long... tids) {
        for (long tid : tids) {
            NaruTask task = session.findTask(tid).orNull();
            if (task != null) {
                task.releaseStepPermit();
            }
        }
    }

    @Override
    public void stepAll() {
        allReadyTasks().forEach(NaruTask::releaseStepPermit);
    }


    // -------------------------------------------------------------------------
    // Event dispatch
    // -------------------------------------------------------------------------

    private List<NaruEventSubscription> findMatchingSubscriptions(
            NaruTask task, NaruEvent event) {
        List<NaruEventSubscription> matching = new ArrayList<>();
        for (Map.Entry<String, NaruEventSubscription> entry
                : task.eventSubscriptions().entrySet()) {
            NaruEventSubscription sub = entry.getValue();
            if (sub.filter().test(event)) {
                matching.add(sub);
            }
        }
        return matching;
    }

    // -------------------------------------------------------------------------
    // Worker loop
    // -------------------------------------------------------------------------


    @Override
    public void runRetention() {
        if (runningRetention) {
            return;
        }
        try {
            runningRetention = true;
            if (!stopped && !shutdownRequested) {
                if (isHeld()) {
                    return;
                }
                switch (schedulerStatus) {
                    case KILLED:
                    case STOPPING:
                    case STOPPED:
                        return;
                }
                long now = System.currentTimeMillis();
                for (NaruEvent e : session.eventLog().scan(0, null)) {
                    if (e.nextCheckMillis() <= now && e.shouldDrop()) {
                        session.eventLog().drop(e.seq());
                    }
                }
            }
        } finally {
            runningRetention = false;
        }
    }

    @Override
    public void runBlockedDrain() {
        if (runningBlockedDrain) {
            return;
        }
        try {
            runningBlockedDrain = true;
            if (!stopped && !shutdownRequested) {
                if (isHeld()) {
                    return;
                }
                switch (schedulerStatus) {
                    case KILLED:
                    case STOPPING:
                    case STOPPED:
                        return;
                }
                for (NaruTask task : session.tasks()) {
                    if (task.status() == NaruTaskStatus.BLOCKED_ON_EVENT) {
                        drainInbox(task);
                        if (task.status() == NaruTaskStatus.READY) {
                            enqueue(task);
                        }
                    }
                }
            }
        } finally {
            runningBlockedDrain = false;
        }
    }


    private void workerLoop(ThreadInfo ti) {
        try {
            while (!stopped && !shutdownRequested && !ti.stopped) {
                NaruTask task = nextReadyTask();

                // poison pill or null means exit
                if (task == null || task == NaruPoisonTask.INSTANCE) break;

                activeWorkers.incrementAndGet();
                try {
                    // 1. scheduler-level hold: wait out a stop-the-world
                    awaitHold();
                    if (stopped || shutdownRequested) break;

                    // 2. mode-dependent clearance (step/throttle)
                    awaitClearance(task);
                    if (stopped) break;

                    // 3. drain inbox before tick
                    beginTick();
                    try {
                        this.tick(task);
                    } finally {
                        endTick();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } finally {
                    int remaining = activeWorkers.decrementAndGet();

                    // if last worker done and stopping
                    if (remaining == 0 && shutdownRequested) {
                        schedulerStatus = NaruSchedulerStatus.STOPPED;
                    }
                }
                notifyTickDone(task);
            }
        } finally {
            workerThreadInfos.remove(ti.index, ti);
            if (workerThreadInfos.isEmpty()) {
                schedulerStatus = NaruSchedulerStatus.STOPPED;
            }
        }
    }

    // -------------------------------------------------------------------------
    // Inbox drain
    // -------------------------------------------------------------------------

    private void drainInbox(NaruTask task) {

        // PHASE 1: pull from session log into inbox
        session.eventLog()
                .scan(task.inbox().watermark(),
                        event -> {
                            boolean targetMatch = event.target().test(task);
                            boolean notConsumed = !event.isConsumedBy(task.id());
//                            session.log(NaruLogMode.SCHEDULER,
//                                    NMsg.ofC("[%s] scan event[%s/%s] for task[%s]: target=%s notConsumed=%s",
//                                            task.id(), event.seq(), event.name(), task.id(), targetMatch, notConsumed));
                            return targetMatch && notConsumed;
                        }
                )
                .forEach(event -> {
                    event.markVisited(task.id());
                    task.inbox().push(event.seq());
                });
        Set<Long> toConsume = new LinkedHashSet<>();

        // PHASE 2: peek for /on subscriptions
        NaruEvent onMatch = task.inbox().peek(null);
        if (onMatch != null) {
            List<NaruEventSubscription> subs = findMatchingSubscriptions(task, onMatch);
            if (!subs.isEmpty()) {
                for (NaruEventSubscription sub : subs) {
                    injectRoutine(task, onMatch, sub);
                    if (sub.once()) {
                        task.eventSubscriptions().remove(onMatch.name());
                    }
                }
                toConsume.add(onMatch.seq());
            }
        }

        // PHASE 3: peek for /wait condition
        if (task.status() == NaruTaskStatus.BLOCKED_ON_EVENT) {
            NaruEventFilter filter = task.awaitFilter();
            if (filter != null) {
                NaruEvent waitMatch = task.inbox().peek(filter);
                if (waitMatch != null) {
                    task.addAwaitReceived(waitMatch);
                    task.awaitFilter(null);
                    task.frame().setLocalVar("event", waitMatch.toElement());
                    ((NaruTaskSchedulerView) task).status(NaruTaskStatus.READY);
                    toConsume.add(waitMatch.seq());
                }
            }
        }

// PHASE 4: consume
        for (long seq : toConsume) {
            task.inbox().consume(seq);  // remove from inbox
            session.eventLog().markConsumed(seq, task.id());
        }
    }

    private void injectRoutine(NaruTask task, NaruEvent event,
                               NaruEventSubscription sub) {
        NaruTaskFrame f = task.pushFrame( null, false);
        f.setLocalVar("event", event.toElement());
        task.addStatements(
                session
                        .routine(sub.routineName(), task, true).get()
                        .getIndexedLines().stream()
                        .map(x -> task.parseStatement(x.command()).orNull())
                        .filter(x -> x != null)
                        .toArray(NaruStatement[]::new)
        );
    }


    // -------------------------------------------------------------------------
    // Requeue
    // -------------------------------------------------------------------------

    public void requeue(NaruTask task) {
        if (task.isHeld()) return;
        switch (task.status()) {
            case READY:
                enqueue(task);
                break;
            case DONE:
            case FAILED: {
                // notify parent
                onTaskStatusChanged(task); // clear foreground if needed
                break;
            }
            case KILLED:
                onTaskStatusChanged(task); // clear foreground if needed
                break;
            case BLOCKED_ON_INPUT: {
                ((NaruSessionImpl) session).onInputRequested(task); // ← wake readline thread
                onTaskStatusChanged(task);
                break;
            }
            case BLOCKED_ON_EVENT:
                onTaskStatusChanged(task); // clear foreground if needed
                break;
        }
    }

    public void onTaskStatusChanged(NaruTask task) {
    }

    public void enqueue(NaruTask task) {
        if (readyQueue.contains(task)) {
            return;
        }
        readyQueue.offer(task);
    }

    // -------------------------------------------------------------------------
    // Clearance and notification
    // -------------------------------------------------------------------------

    private void awaitClearance(NaruTask task) throws InterruptedException {
        switch (task.schedulerMode()) {
            case AUTO:
                break;
            case STEP:
                task.acquireStepPermit();
                break;
            case THROTTLED:
                Thread.sleep(((NaruSessionImpl) session).getSchedulerThrottleDelayMs());
                break;
        }
    }

    private void notifyTickDone(NaruTask task) {
        switch (task.schedulerMode()) {
            case STEP:
            case THROTTLED:
                //((NaruSessionImpl)session).onTickDone(task);
                break;
            case AUTO:
                break;
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private NaruTask nextReadyTask() {
        try {
            return readyQueue.take();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private NaruTask peekReady() {
        return readyQueue.peek();
    }

    private List<NaruTask> allReadyTasks() {
        List<NaruTask> all = new ArrayList<>();
        all.addAll(readyQueue);
        return all;
    }

    public void ready(long id) {
        NaruTask task = session.findTask(id).orNull();
        if (task == null) return;
        ((NaruTaskSchedulerView) task).status(NaruTaskStatus.READY);
        enqueue(task);
    }


    // -------------------------------------------------------------------------
    // Introspection
    // -------------------------------------------------------------------------

    @Override
    public NaruSchedulerStatus status() {
        return schedulerStatus;
    }

    @Override
    public int workerCount() {
        return getThreadInfos().size();
    }

    @Override
    public int activeCount() {
        return activeWorkers.get();
    }

    @Override
    public int readyCount() {
        return readyQueue.size();
    }
}
