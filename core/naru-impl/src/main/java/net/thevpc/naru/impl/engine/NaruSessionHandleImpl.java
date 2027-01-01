package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.agent.*;
import net.thevpc.naru.api.agent.NaruLogMode;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;
import net.thevpc.nuts.text.NMsgSnapshot;
import net.thevpc.naru.api.registry.NaruDirective;
import net.thevpc.naru.api.registry.NaruTool;
import net.thevpc.naru.api.registry.NaruToolTag;
import net.thevpc.naru.api.scheduler.NaruTaskMode;
import net.thevpc.naru.api.scheduler.NaruTaskStatus;
import net.thevpc.naru.api.store.*;
import net.thevpc.naru.api.model.NaruChunkKind;
import net.thevpc.naru.api.model.NaruStreamChunkData;
import net.thevpc.naru.api.model.NaruModelFilter;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.interaction.NaruTerminalInteraction;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.util.NException;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Predicate;

/**
 * Backend turn handle. Hydration and activation happen on the first submit, not build.
 */
final class NaruSessionHandleImpl implements NaruSessionHandle {
    private static final ConcurrentMap<String, Live> LIVE = new ConcurrentHashMap<>();
    private static final ConcurrentMap<String, Object> LOCKS = new ConcurrentHashMap<>();
    private static final Object LIVE_LOCK = new Object();
    /**
     * Runs between a session's idle check and its hibernation; tests use it to make a submit
     * land in that window, which is otherwise a few instructions wide.
     */
    static volatile Runnable beforeHibernate;
    /** The longest a driven turn waits without a signal before looking again. */
    private static final long WAKE_UP_MILLIS = 250;
    /** Runs once a session is marked hibernating, before it is saved; see {@link #beforeHibernate}. */
    static volatile Runnable whileHibernating;
    /** One virtual thread per turn being driven: it mostly waits for the session to settle. */
    private static final ExecutorService WORKERS = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("naru-turn-", 0).factory());

    private final NaruWorkspaceImpl agent;
    /**
     * The caller's stated session directory, or null: when null and a project is given,
     * the project's folder becomes the session directory at activation.
     */
    private final NPath sessionDir;
    /**
     * Project reference resolved at activation; supplies initial values only.
     */
    private final String projectRef;
    /**
     * The opaque user string seeded on a newly created session.
     */
    private final String userSeed;
    private final NaruInteraction customInteraction;
    private final NaruTaskSpec task;
    private final String id;
    private final NaruSessionStore requestedStore;
    private final NaruSessionScope newScope;
    private final NaruInputBlockPolicy inputPolicy;
    private final Duration grace;
    private final boolean streaming;
    private final NaruBusyPolicy busy;
    private final NaruTurnEventListener listener;
    private final int maxLive;
    private final boolean checkpointEachMessage;
    private final Duration capacityTimeout;
    private final NaruSessionListener sessionListener;
    private final Predicate<NaruDirective> directiveFilter;
    private final Predicate<NaruTool> toolFilter;
    private final Predicate<NaruToolTag> tagFilter;
    private final NaruModelFilter modelFilter;
    /**
     * A name the host chose at creation, or null for a placeholder.
     */
    private final String sessionName;
    /**
     * Whether the first task is a conversation: it parks on input after each turn, which is
     * what lets the handle hibernate the session between turns instead of completing it.
     */
    private final boolean interactive;

    NaruSessionHandleImpl(NaruWorkspaceImpl agent, NPath sessionDir, NaruInteraction interaction,
                          NaruTaskSpec task, String id, NaruSessionStore store, NaruSessionScope scope,
                          NaruInputBlockPolicy inputPolicy, Duration grace, boolean streaming,
                          NaruBusyPolicy busy, NaruTurnEventListener listener, int maxLive,
                          boolean checkpointEachMessage,
                          Duration capacityTimeout,
                          NaruSessionListener sessionListener, Predicate<NaruDirective> directiveFilter,
                          Predicate<NaruTool> toolFilter, Predicate<NaruToolTag> tagFilter,
                          NaruModelFilter modelFilter, String projectRef, String userSeed,
                          String sessionName, boolean interactive) {
        this.agent = agent;
        this.sessionDir = sessionDir;
        this.customInteraction = interaction;
        this.projectRef = projectRef;
        this.userSeed = userSeed;
        this.sessionName = sessionName;
        this.interactive = interactive;
        this.task = task;
        this.id = id == null || id.isBlank() ? UUID.randomUUID().toString() : id;
        this.requestedStore = store;
        this.newScope = scope == null ? NaruSessionScope.PRIVATE : scope;
        this.inputPolicy = inputPolicy == null ? NaruInputBlockPolicy.HIBERNATE : inputPolicy;
        this.grace = grace == null ? Duration.ZERO : grace;
        this.streaming = streaming;
        this.busy = busy == null ? NaruBusyPolicy.REJECT : busy;
        this.listener = listener;
        this.maxLive = maxLive;
        this.sessionListener = sessionListener;
        this.checkpointEachMessage = checkpointEachMessage;
        this.capacityTimeout = capacityTimeout == null ? Duration.ofSeconds(30) : capacityTimeout;
        this.directiveFilter = directiveFilter;
        this.toolFilter = toolFilter;
        this.tagFilter = tagFilter;
        this.modelFilter = modelFilter;
    }

    @Override
    public String id() {
        return id;
    }

    /**
     * Submits a turn. A session that is being saved for hibernation is not busy: its last turn
     * is over, and the save is housekeeping the caller cannot see. So whatever the busy policy,
     * the submit waits for the save (at most the capacity timeout) and serves the turn from
     * the session the store now holds. Only a timeout reports it busy.
     */
    @Override
    public NaruTurn submit(NaruInput input) {
        Objects.requireNonNull(input, "input");
        long deadline = System.nanoTime() + capacityTimeout.toNanos();
        while (true) {
            CompletableFuture<Void> saving;
            try {
                return submitOnce(input);
            } catch (HibernationInProgress h) {
                saving = h.saving;
            }
            // outside every lock: the save does not need them, but the next submit does
            try {
                saving.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (TimeoutException e) {
                throw new NaruSessionBusyException(id);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new NaruSessionBusyException(id);
            } catch (ExecutionException e) {
                // the save failed and the session stays live; the next attempt finds it so
            }
        }
    }

    /** Thrown inside {@link #submitOnce} to leave its locks before waiting on {@link #saving}. */
    private static final class HibernationInProgress extends RuntimeException {
        final CompletableFuture<Void> saving;

        HibernationInProgress(CompletableFuture<Void> saving) {
            super(null, null, false, false);
            this.saving = saving;
        }
    }

    private NaruTurn submitOnce(NaruInput input) {
        Object lock = LOCKS.computeIfAbsent(id, x -> new Object());
        synchronized (lock) {
            Live live;
            synchronized (LIVE_LOCK) {
                live = LIVE.get(id);
                if (live != null && live.started && !live.session.isRunning() && !live.session.hasLiveTasks()) {
                    LIVE.remove(id, live);
                    live = null;
                }
                if (live == null) {
                    try {
                        ensureCapacity();
                        live = activate();
                        LIVE.put(id, live);
                    } catch (NaruCapacityException capacity) {
                        Pending pending = new Pending(input, customInteraction);
                        WORKERS.execute(() -> awaitCapacity(pending, System.nanoTime() + capacityTimeout.toNanos()));
                        return new TurnImpl(pending, null);
                    }
                }
            }
            Pending pending = new Pending(input, customInteraction);
            synchronized (live.monitor) {
                if (live.hibernating.get()) throw new HibernationInProgress(live.saving);
                live.submits++;
                live.lastUse = System.nanoTime();

                // Idempotent retries return the original persisted outcome, never re-running it.
                NaruTurnResult prior = live.session.turnOutcome(input.idempotencyKey());
                if (prior != null) {
                    pending.future.complete(prior);
                    return new TurnImpl(pending, live);
                }
                if (input.idempotencyKey() != null) {
                    for (Pending other : live.turns) {
                        if (other != pending && input.idempotencyKey().equals(other.input.idempotencyKey())) {
                            other.future.whenComplete((r, e) -> {
                                if (e != null) pending.future.completeExceptionally(e);
                                else pending.future.complete(r);
                            });
                            return new TurnImpl(pending, live);
                        }
                    }
                }
                if (input.idempotencyKey() != null && live.session.hasDeliveredInputKey(input.idempotencyKey())) {
                    pending.future.complete(NaruTurnResult.hibernated(live.session.pendingInputs(), false));
                    return new TurnImpl(pending, live);
                }
                pending.events = new TurnEvents(listener, streaming, live.sequence);
                live.turns.add(pending);
                try {
                    List<NaruPendingInput> inputs = live.session.pendingInputs();
                    boolean awaiting = awaitingInput(live.session);
                    boolean activeCurrent = live.current != null;
                    if (live.started && !inputs.isEmpty() && !activeCurrent) {
                        // idle session parked on input: this turn starts immediately
                        NaruPendingInput target = chooseInput(inputs, input.requestId());
                        live.current = pending;
                        pending.targetTaskId = target.taskId();
                        live.interaction.useFor(pending.interaction, live.session);
                        live.interaction.events = pending.events;
                        boolean delivered = live.session.deliverPendingInput(
                                target.requestId(), input.text(), input.images(), input.idempotencyKey());
                        if (!delivered) {
                            live.current = null;
                            pending.targetTaskId = -1;
                            live.turns.remove(pending);
                            throw new IllegalStateException("pending input request expired: " + target.requestId());
                        }
                        pending.delivered = true;
                    } else if (live.started && !inputs.isEmpty() && activeCurrent) {
                        // active turn is still settling: preserve FIFO without overwriting its output routing
                        live.queued.add(pending);
                    } else if (live.started && awaiting) {
                        live.queued.add(pending);
                    } else if (live.started && !live.session.tasks().isEmpty()) {
                        if (busy == NaruBusyPolicy.REJECT) {
                            live.turns.remove(pending);
                            pending.events.close();
                            throw new NaruSessionBusyException(id);
                        }
                        if (busy == NaruBusyPolicy.INTERRUPT) {
                            live.interrupted = true;
                            for (NaruTask t : live.session.tasks()) {
                                if (!t.status().isCompleted()) t.cancel("interrupted by a new turn");
                            }
                            live.turns.remove(pending);
                            pending.events.close();
                            live.changes++;
                            live.monitor.notifyAll();
                            throw new NaruSessionBusyException(id);
                        }
                        live.queued.add(pending);
                    } else {
                        live.queued.add(pending);
                        if (!live.started) {
                            live.session.start();
                            live.started = true;
                        }
                    }
                    live.changes++;
                    live.monitor.notifyAll();
                } catch (RuntimeException e) {
                    if (pending.events != null) pending.events.close();
                    throw e;
                }
            }
            Live selectedLive = live;
            if (selectedLive.driving.compareAndSet(false, true)) {
                WORKERS.execute(() -> awaitTurn(selectedLive, pending));
            }
            return new TurnImpl(pending, selectedLive);
        }
    }

    @Override
    public NaruSession openSession() {
        Object lock = LOCKS.computeIfAbsent(id, x -> new Object());
        synchronized (lock) {
            Live live;
            boolean startedNow = false;
            synchronized (LIVE_LOCK) {
                live = LIVE.get(id);
                if (live == null) {
                    ensureCapacity();
                    live = activate();
                    LIVE.put(id, live);
                    live.session.start();
                    live.started = true;
                    startedNow = true;
                } else if (!live.started) {
                    live.session.start();
                    live.started = true;
                    startedNow = true;
                }
            }
            if (startedNow) {
                synchronized (live.monitor) {
                    live.changes++;
                    live.monitor.notifyAll();
                }
            }
            return live.session;
        }
    }

    /** Make {@code pending} the active turn whose output goes to its interaction. Called under the live monitor. */
    /**
     * Requests cancellation of the work driven by the live session: marks the turn outcome
     * INTERRUPTED and cancels its active task(s). The driver completes the futures once the
     * session has no live tasks, exactly as the busy-interrupt path does.
     */
    private static boolean cancelLive(Live live, Pending pending) {
        if (pending == null || pending.future.isDone()) return false;
        List<NaruTask> toCancel = new ArrayList<>();
        synchronized (live.monitor) {
            if (pending.future.isDone()) return false;
            live.interrupted = true;
            for (NaruTask t : live.session.tasks()) {
                if (t != null && !t.status().isCompleted()) toCancel.add(t);
            }
            // Do not wake the driver before the tasks are actually cancelled: it could
            // observe KILLED status while the session is still stopping and start a
            // stop-the-world save that waits on the worker still inside the running tick.
        }
        for (NaruTask t : toCancel) {
            try {
                t.cancel("cancelled by user");
            } catch (RuntimeException ignored) {
                // cancellation is best-effort per task; the driver still sees the status changes
            }
        }
        // A pending turn may arrive just before its task is registered; wake the driver again.
        synchronized (live.monitor) {
            live.changes++;
            live.monitor.notifyAll();
        }
        return true;
    }

    private void activateCurrent(Live live, Pending pending, long targetTaskId) {
        live.current = pending;
        pending.targetTaskId = targetTaskId;
        live.interaction.useFor(pending.interaction, live.session);
        live.interaction.events = pending.events;
    }

    /**
     * A task turn is settled once the task it was delivered to either parked for the next input
     * again or reached a terminal state. Reading the task is a field read; a task that
     * deregistered between delivery and this check is settled too.
     */
    private static boolean currentSettled(Live live) {
        Pending current = live.current;
        if (current == null || !current.delivered) return false;
        NaruTask task = live.session.findTask(current.targetTaskId).orNull();
        if (task == null) return true;
        NaruTaskStatus status;
        try {
            status = task.status();
        } catch (RuntimeException e) {
            return true;
        }
        return status.isCompleted() || status == NaruTaskStatus.BLOCKED_ON_INPUT;
    }

    /**
     * Delivers the head of the live queue to one of the session's pending input requests.
     * Queue delivery is centralized in the driver thread so a turn is only activated after
     * the previous one has been answered and completed.
     */
    private boolean deliverQueuedIfPossible(Live live) {
        List<NaruPendingInput> inputs = live.session.pendingInputs();
        if (inputs.isEmpty()) return false;
        Pending next = null;
        NaruPendingInput target = null;
        synchronized (live.monitor) {
            if (live.current != null || live.queued.isEmpty()) return false;
            Pending head = live.queued.peek();
            if (head.input.requestId() != null) {
                for (NaruPendingInput candidate : inputs) {
                    if (head.input.requestId().equals(candidate.requestId())) {
                        target = candidate;
                        break;
                    }
                }
                if (target == null) return false;
            } else {
                if (inputs.size() != 1) {
                    throw new NaruAmbiguousInputException(inputs);
                }
                target = inputs.get(0);
            }
            live.queued.poll();
            live.delivering++;
            next = head;
            activateCurrent(live, head, target.taskId());
        }
        boolean delivered = false;
        try {
            NaruTurnResult prior = live.session.turnOutcome(next.input.idempotencyKey());
            if (prior != null) {
                synchronized (live.monitor) {
                    live.turns.remove(next);
                    if (live.current == next) live.current = null;
                }
                next.future.complete(prior);
                if (next.events != null) next.events.close();
                return true;
            }
            delivered = live.session.deliverPendingInput(target.requestId(), next.input.text(),
                    next.input.images(), next.input.idempotencyKey());
            if (delivered) {
                next.delivered = true;
            }
            return delivered;
        } finally {
            synchronized (live.monitor) {
                live.delivering--;
                if (!delivered && live.current == next) {
                    live.current = null;
                    live.turns.remove(next);
                    if (next.events != null) next.events.close();
                    next.future.complete(NaruTurnResult.failed(
                            new IllegalStateException("pending input request expired: " + target.requestId()), false));
                }
                live.changes++;
                live.monitor.notifyAll();
            }
        }
    }

    /** Some task is live, and every live task is parked waiting for input. */
    private static boolean awaitingInput(NaruSession session) {
        boolean any = false;
        for (NaruTask t : session.tasks()) {
            if (t.status().isCompleted()) continue;
            if (t.status() != NaruTaskStatus.BLOCKED_ON_INPUT) return false;
            any = true;
        }
        return any;
    }

    private NaruPendingInput chooseInput(List<NaruPendingInput> requests, String requestId) {
        if (requestId != null) {
            return requests.stream().filter(r -> requestId.equals(r.requestId())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("no pending input request '" + requestId + "'"));
        }
        if (requests.size() != 1) throw new NaruAmbiguousInputException(requests);
        return requests.get(0);
    }

    private Live activate() {
        TurnInteraction interaction = new TurnInteraction(customInteraction, listener, streaming, this::onInputRequested);
        // the effective-value rule at activation, mirroring NaruSessionBuilder.build():
        // explicit directory, else the project's folder, else the workspace default; a
        // project reference naming nothing is an error before any state is written
        NaruSessionGroup project = null;
        if (projectRef != null && !projectRef.isBlank()) {
            project = agent.sessionGroup(projectRef).orNull();
            if (project == null) {
                throw new net.thevpc.nuts.util.NIllegalArgumentException(
                        NMsg.ofC("project not found: %s", projectRef));
            }
        }
        NPath dir = sessionDir != null
                ? sessionDir
                : (project != null && project.folder() != null ? project.folder() : agent.defaultSessionDir());
        NaruSessionImpl session = new NaruSessionImpl(agent, dir, interaction, true,
                sessionListener, directiveFilter, toolFilter, tagFilter, modelFilter, requestedStore);
        session.configureTurnPersistence(true, checkpointEachMessage);
        NaruSessionStore store = requestedStore == null ? session.rawSessionStore() : requestedStore;
        NaruSessionScope scope = store.scopeOf(id).orElse(newScope);
        if (store.exists(id, scope)) {
            session.loadStored(id, scope);
        } else {
            session.initializeHandleId(id, scope);
            // creation-time seeding only: a resumed session keeps its stored project and user
            session._setProjectId(project == null ? null : project.id());
            session._setUserName(userSeed != null ? userSeed : (project == null ? null : project.user()));
            if (sessionName != null) {
                session.rename(sessionName, NaruSessionNameSource.USER);
            }
            if (task != null || interactive) {
                NaruTask initial = session.newTask(task != null ? task : NaruTaskSpec.of().resolveNameOr("naru"));
                if (interactive) {
                    initial.taskMode(NaruTaskMode.INTERACTIVE);
                    initial.fg();
                }
                initial.unhold();
            }
        }
        Live live = new Live(session, scope, interaction);
        session.addSessionListener(live.listener());
        return live;
    }

    private void onInputRequested(NaruInputRequest request) {
        Live live = LIVE.get(id);
        if (live == null) return;
        synchronized (live.monitor) {
            live.changes++;
            live.monitor.notifyAll();
        }
    }

    private void awaitTurn(Live live, Pending pending) {
        try {
            long idleSince = 0;
            while (true) {
                if (live.hibernated) {
                    // hibernated by someone else (evicted to make room): nothing left to drive
                    return;
                }
                long seenChanges;
                synchronized (live.monitor) {
                    seenChanges = live.changes;
                }
                long seenSubmits = live.submits;

                // A parked task with no active turn takes the next queued input, one turn at a time.
                if (live.current == null && live.started && deliverQueuedIfPossible(live)) {
                    idleSince = 0;
                    continue;
                }
                // If the active turn settled and another input is queued, answer it before starting
                // the next turn so callers receive one outcome per submission in order.
                if (live.current != null && live.current.delivered && currentSettled(live)) {
                    boolean queued;
                    synchronized (live.monitor) {
                        queued = !live.queued.isEmpty() || live.delivering > 0;
                    }
                    if (queued) {
                        completeCurrent(live, NaruTurnStatus.AWAITING_INPUT,
                                live.session.pendingInputs(), null);
                        idleSince = 0;
                        continue;
                    }
                }
                boolean hasTasks = live.session.hasLiveTasks();
                if (live.started && !hasTasks) {
                    NaruTurnStatus status = live.interrupted
                            ? NaruTurnStatus.INTERRUPTED : NaruTurnStatus.COMPLETED;
                    // read before the idle checks below, which run outside the monitor
                    // (kept above for the task-completion path to compare driver liveness)
                    List<NaruPendingInput> pendingInputs = live.session.pendingInputs();
                    boolean lagged = pending != null && pending.events != null && pending.events.lagged();
                    NaruTurnResult result = live.interrupted
                            ? NaruTurnResult.interrupted(pendingInputs, lagged)
                            : NaruTurnResult.completed(lagged);
                    live.recordOutcomes(result);
                    // An interrupted session has already stopped and persisted its terminal
                    // task transitions; a stop-the-world save here can wait forever on a
                    // worker still unwinding the cancelled tick.
                    if (!live.interrupted && live.session.isRunning()) {
                        live.session.save();
                    }
                    // released before reported, as in hibernateLive
                    LIVE.remove(id, live);
                    live.finishAll(result);
                    return;
                }
                boolean activeSettled = live.current != null && live.current.delivered && currentSettled(live);
                boolean undelivered;
                synchronized (live.monitor) {
                    undelivered = !live.queued.isEmpty() || live.delivering > 0;
                }
                boolean canIdle = (live.current == null || activeSettled) && !undelivered;
                if (inputPolicy == NaruInputBlockPolicy.HIBERNATE && canIdle && live.session.isHibernateEligible()) {
                    if (idleSince == 0) idleSince = System.nanoTime();
                    if (!grace.isZero()) {
                        // pooled: the turn is answered now; the session stays warm for the next
                        // message and only hibernates if none comes within the grace
                        reportAwaitingInput(live, seenSubmits, seenChanges);
                    }
                    if (System.nanoTime() - idleSince >= grace.toNanos()) {
                        Runnable hook = beforeHibernate;
                        if (hook != null) hook.run();
                        if (hibernateLive(live, seenSubmits, seenChanges)) {
                            return;
                        }
                        idleSince = 0;
                    }
                } else {
                    idleSince = 0;
                }
                long timeoutMillis = WAKE_UP_MILLIS;
                if (idleSince != 0) {
                    long left = grace.toMillis() - (System.nanoTime() - idleSince) / 1_000_000;
                    timeoutMillis = Math.max(1, Math.min(timeoutMillis, left));
                }
                synchronized (live.monitor) {
                    if (live.changes == seenChanges) {
                        live.monitor.wait(timeoutMillis);
                    }
                }
            }
        } catch (Throwable e) {
            boolean lagged = pending != null && pending.events != null && pending.events.lagged();
            if (pending != null && pending.events != null) {
                pending.events.emit(NaruTurnEvent.Kind.ERROR,
                        new NMsgSnapshot(NException.getErrorFormattedMessage(e)).toElement());
            }
            NaruTurnResult failed = NaruTurnResult.failed(e, lagged);
            live.recordOutcomes(failed);
            try {
                if (live.session.isRunning()) live.session.save();
            } catch (RuntimeException ignored) {
            }
            // released before reported, as in hibernateLive: a retry must not find it busy
            LIVE.remove(id, live);
            live.finishAll(failed);
        }
    }

    private void completeCurrent(Live live, NaruTurnStatus status,
                                 List<NaruPendingInput> pendingInputs, Throwable failure) {
        Pending active;
        synchronized (live.monitor) {
            active = live.current;
            if (active == null) return;
            live.turns.remove(active);
            live.current = null;
            live.changes++;
            live.monitor.notifyAll();
        }
        NaruTurnResult result = new NaruTurnResult(status, pendingInputs,
                active.events != null && active.events.lagged(), failure);
        if (active.input.idempotencyKey() != null) {
            live.session.recordTurnOutcome(active.input.idempotencyKey(), result);
        }
        if (live.session.isRunning()) {
            live.session.save();
        }
        active.future.complete(result);
        if (active.events != null) active.events.close();
    }

    private void ensureCapacity() {
        if (LIVE.size() < maxLive) return;
        Live candidate = null;
        long candidateSubmits = 0;
        long candidateChanges = 0;
        for (Live x : LIVE.values()) {
            long seen = x.submits;
            long changed;
            synchronized (x.monitor) {
                changed = x.changes;
            }
            if (x.session.isHibernateEligible() && (candidate == null || x.lastUse < candidate.lastUse)) {
                candidate = x;
                candidateSubmits = seen;
                candidateChanges = changed;
            }
        }
        if (candidate == null) throw new NaruCapacityException(maxLive);
        try {
            if (!hibernateLive(candidate, candidateSubmits, candidateChanges)) throw new NaruCapacityException(maxLive);
            LIVE.remove(candidate.session.uuid(), candidate);
        } catch (RuntimeException e) {
            throw new NaruCapacityException(maxLive);
        }
    }

    private void awaitCapacity(Pending pending, long deadline) {
        while (System.nanoTime() < deadline && !pending.future.isDone()) {
            try {
                NaruTurn turn = submit(pending.input);
                turn.result().whenComplete((result, error) -> {
                    if (error != null) pending.future.complete(NaruTurnResult.failed(error, false));
                    else pending.future.complete(result);
                });
                return;
            } catch (NaruCapacityException ignored) {
                try {
                    Thread.sleep(25);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    pending.future.complete(NaruTurnResult.failed(e, false));
                    return;
                }
            } catch (Throwable e) {
                pending.future.complete(NaruTurnResult.failed(e, false));
                return;
            }
        }
        pending.future.complete(NaruTurnResult.failed(new NaruCapacityException(maxLive), false));
    }

    /**
     * Hibernates {@code live} unless something happened since its idle check.
     * <p>
     * That check reads the session outside the monitor (taking it there would order it against
     * the task locks the session's listeners hold), so the session can wake between the check
     * and this call: a submit landing, or a queued input on its way to the task (the queue is
     * already empty, the task not yet running). Hibernating then failed, the session no longer
     * quiescent. Under the monitor, the submit count and the change count (bumped by every
     * task status change) say whether anything did.
     *
     * @return whether it hibernated; {@code false} leaves the session live
     */
    /**
     * Completes the turns of a settled, still loaded session with
     * {@link NaruTurnStatus#AWAITING_INPUT}, saved first, unless something happened since the idle check:
     * a turn submitted in between must not be reported answered before it ran. The futures
     * complete outside the monitor, since a caller may submit again from their callback.
     */
    private void reportAwaitingInput(Live live, long seenSubmits, long seenChanges) {
        Pending active;
        synchronized (live.monitor) {
            if (live.current == null || live.submits != seenSubmits || live.changes != seenChanges
                    || !live.queued.isEmpty() || live.delivering > 0) {
                return;
            }
            active = live.current;
        }
        // answered means durable: a pooled session is otherwise first written when it
        // hibernates, and a crash before that lost the whole conversation. The history is
        // appended, not rewritten, and save() syncs the store's log
        List<NaruPendingInput> pendingInputs = live.session.pendingInputs();
        NaruTurnResult result = NaruTurnResult.awaitingInput(pendingInputs,
                active.events != null && active.events.lagged());
        if (active.input.idempotencyKey() != null) {
            live.session.recordTurnOutcome(active.input.idempotencyKey(), result);
        }
        live.session.save();
        synchronized (live.monitor) {
            if (live.current == active) {
                live.turns.remove(active);
                live.current = null;
                live.changes++;
                live.monitor.notifyAll();
            }
        }
        active.future.complete(result);
        if (active.events != null) active.events.close();
    }

    /** Whether a conversation is loaded right now; for tests of the pool. */
    static boolean isLive(String id) {
        return LIVE.containsKey(id);
    }

    /** Leaves {@code live} running: a submit that waited on this hibernation retries. */
    private static boolean backOff(Live live, CompletableFuture<Void> saving) {
        live.hibernating.set(false);
        saving.complete(null);
        return false;
    }

    private boolean hibernateLive(Live live, long seenSubmits, long seenChanges) {
        CompletableFuture<Void> saving = new CompletableFuture<>();
        synchronized (live.monitor) {
            if (live.submits != seenSubmits || live.changes != seenChanges || !live.queued.isEmpty()
                    || live.delivering > 0) return false;
            if (!live.hibernating.compareAndSet(false, true)) return false;
            live.saving = saving;
        }
        try {
            Runnable hook = whileHibernating;
            if (hook != null) hook.run();
            // checked again before announcing anything: the counts above cannot see a status
            // already written whose listeners have not run yet
            if (!live.session.isHibernateEligible()) {
                return backOff(live, saving);
            }
            TurnEvents events = live.events();
            events.emit(NaruTurnEvent.Kind.HIBERNATING, null);
            List<NaruPendingInput> pendingInputs = live.session.pendingInputs();
            NaruTurnResult result = NaruTurnResult.hibernated(pendingInputs, events.lagged());
            // recorded before tryHibernate saves the session metadata, so a retry after wake returns
            // the original outcome instead of re-running the turn
            live.recordOutcomes(result);
            if (!live.session.tryHibernate()) {
                // the same, in the instant since: nothing was saved or torn down
                return backOff(live, saving);
            }
            events.emit(NaruTurnEvent.Kind.HIBERNATED, null);
            // out of LIVE before anyone hears "hibernated": a caller that submits its next turn
            // on that news must rehydrate from the store, not find this entry still hibernating
            // and be told the session is busy
            LIVE.remove(live.session.uuid(), live);
            live.hibernated = true;
            live.finishAll(result);
            // only now, out of LIVE: a waiting submit retries and activates from the store
            saving.complete(null);
            return true;
        } catch (RuntimeException e) {
            live.hibernating.set(false);
            saving.completeExceptionally(e);
            throw e;
        }
    }

    @Override
    public void close() {
    }

    private final class TurnImpl implements NaruTurn {
        private final Pending pending;
        private final Live live;

        TurnImpl(Pending pending, Live live) {
            this.pending = pending;
            this.live = live;
        }

        public CompletableFuture<NaruTurnResult> result() {
            return pending.future;
        }

        public boolean cancel() {
            Pending p = pending;
            if (p == null || p.future.isDone()) return false;
            if (live == null) {
                // still waiting for a session slot: complete the turn without activating a session
                if (!p.future.complete(NaruTurnResult.interrupted(List.of(), false))) return false;
                if (p.events != null) p.events.close();
                return true;
            }
            return cancelLive(live, p);
        }

        public void disconnect() {
            // Detach the event subscriber only; the turn keeps running and persists.
            Pending p = pending;
            if (p != null) {
                p.disconnected = true;
                if (p.events != null) p.events.disconnect();
            }
        }
    }

    private static final class Pending {
        final NaruInput input;
        final NaruInteraction interaction;
        final CompletableFuture<NaruTurnResult> future = new CompletableFuture<>();
        volatile TurnEvents events;
        volatile boolean disconnected;
        volatile boolean delivered;
        volatile long targetTaskId = -1L;

        Pending(NaruInput input, NaruInteraction interaction) {
            this.input = input;
            this.interaction = interaction;
        }
    }

    private final class Live {
        final NaruSessionImpl session;
        final NaruSessionScope scope;
        final TurnInteraction interaction;
        final Object monitor = new Object();
        final Deque<Pending> queued = new ArrayDeque<>();
        final List<Pending> turns = new CopyOnWriteArrayList<>();
        final AtomicBoolean driving = new AtomicBoolean();
        final AtomicLong sequence;
        final AtomicBoolean hibernating = new AtomicBoolean();
        /** Set once hibernated: the turn driver of a session evicted by another one stops. */
        volatile boolean hibernated;
        /** Set by INTERRUPT: the running turn completes with {@link NaruTurnStatus#INTERRUPTED}. */
        volatile boolean interrupted;
        /** Completes when the hibernation under way ends; set with {@link #hibernating}. */
        volatile CompletableFuture<Void> saving = CompletableFuture.completedFuture(null);
        /** Turns submitted so far; written under {@link #monitor}, see {@link #hibernateLive}. */
        volatile long submits;
        /** Bumped with every notify on {@link #monitor}, so a waiter knows whether it missed one. */
        long changes;
        /**
         * Inputs taken from {@link #queued} and not yet delivered: the queue is empty and the task
         * still looks parked, yet it is about to run. Without this a turn was reported answered,
         * and a session hibernated, in that gap. Written under {@link #monitor}.
         */
        int delivering;
        volatile Pending current;
        volatile long lastUse = System.nanoTime();
        volatile boolean started;

        Live(NaruSessionImpl session, NaruSessionScope scope, TurnInteraction interaction) {
            this.session = session;
            this.scope = scope;
            this.interaction = interaction;
            this.sequence = interaction.sequence;
        }

        NaruSessionListener listener() {
            return new NaruSessionListener() {
                public void onEventAppended(net.thevpc.naru.api.scheduler.NaruEvent e) {
                }

                public void sessionStarted(NaruSession s) {
                }

                public void sessionStopped(NaruSession s) {
                    synchronized (monitor) {
                        changes++;
                        monitor.notifyAll();
                    }
                }

                public void onSessionReloaded(NaruSession s) {
                }

                public void onMessageComplete(long taskId, String cursor) {
                    Pending p = current;
                    if (p != null && p.events != null)
                        p.events.emit(NaruTurnEvent.Kind.MESSAGE_COMPLETE,
                                NObjectElementBuilder.of().add("taskId", NElement.of(taskId)).add("cursor", NElement.of(cursor)).build()
                        );
                }

                public void onTaskStatusChanged(NaruTask t, NaruTaskStatus oldStatus, NaruTaskStatus newStatus) {
                    // the driver is the single place that delivers queued input, activates turns
                    // and completes their outcomes; status edges only wake it
                    synchronized (monitor) {
                        changes++;
                        monitor.notifyAll();
                    }
                }
            };
        }

        TurnEvents events() {
            return current == null ? interaction.events : current.events;
        }

        void recordOutcomes(NaruTurnResult result) {
            for (Pending p : turns) {
                if (p.input.idempotencyKey() != null) {
                    session.recordTurnOutcome(p.input.idempotencyKey(),
                            new NaruTurnResult(result.status(), result.pendingInputs(),
                                    p.events != null && p.events.lagged(), result.failure()));
                }
            }
        }

        void finishAll(NaruTurnResult result) {
            for (Pending p : turns) {
                p.future.complete(new NaruTurnResult(result.status(), result.pendingInputs(),
                        p.events != null && p.events.lagged(), result.failure()));
                if (p.events != null) p.events.close();
            }
            turns.clear();
            synchronized (monitor) {
                current = null;
                queued.clear();
                changes++;
                monitor.notifyAll();
            }
        }
    }

    private static final class TurnEvents {
        final NaruTurnEventListener listener;
        final boolean streaming;
        final ArrayBlockingQueue<NaruTurnEvent> queue = new ArrayBlockingQueue<>(128);
        final AtomicLong sequence;
        final AtomicBoolean lagged = new AtomicBoolean();
        final Map<NaruLogMode, StringBuilder> fragments = new ConcurrentHashMap<>();
        final AtomicBoolean closed = new AtomicBoolean();
        volatile Thread consumer;

        TurnEvents(NaruTurnEventListener listener, boolean streaming) {
            this(listener, streaming, new AtomicLong());
        }

        TurnEvents(NaruTurnEventListener listener, boolean streaming, AtomicLong sequence) {
            this.listener = listener;
            this.streaming = streaming;
            this.sequence = sequence;
            if (listener != null) {
                consumer = Thread.ofVirtual().name("naru-turn-events").start(() -> {
                    try {
                        while (true) listener.onEvent(queue.take());
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    } catch (Throwable ignored) {
                        lagged.set(true);
                        queue.clear();
                    }
                });
            }
        }

        synchronized void emit(NaruTurnEvent.Kind kind, NElement payload) {
            if (listener == null || lagged.get() || closed.get()) return;
            NaruTurnEvent event = new NaruTurnEvent(sequence.incrementAndGet(), kind, payload);
            if (!queue.offer(event)) {
                lagged.set(true);
                queue.clear();
            }
        }

        boolean lagged() {
            return lagged.get();
        }

        void close() {
            closed.set(true);
            if (consumer != null) consumer.interrupt();
        }

        /** Stop event delivery immediately; used when the subscriber disconnected mid-turn. */
        void disconnect() {
            closed.set(true);
            queue.clear();
            if (consumer != null) consumer.interrupt();
        }
    }

    private static final class TurnInteraction implements NaruInteraction {
        /** The interaction of the handle whose turn this is; see {@link #useFor}. */
        volatile NaruInteraction delegate;
        volatile TurnEvents events;
        final boolean streaming;
        final AtomicLong sequence = new AtomicLong();
        volatile boolean closed;
        final java.util.function.Consumer<NaruInputRequest> inputHook;

        TurnInteraction(NaruInteraction delegate, NaruTurnEventListener listener, boolean streaming,
                        java.util.function.Consumer<NaruInputRequest> inputHook) {
            this.delegate = delegate instanceof NaruTerminalInteraction ? null : delegate;
            this.events = new TurnEvents(listener, streaming, sequence);
            this.streaming = streaming;
            this.inputHook = inputHook;
        }

        public void open(NaruSession session) {
            closed = false;
            if (delegate != null) delegate.open(session);
        }

        /**
         * Makes the next turn's output go to {@code next}, the interaction of the handle that
         * submitted it. A pooled session stays loaded across turns, and each request of a
         * server brings an interaction of its own: without this, every warm turn wrote to the
         * one the session was activated with, and later requests got nothing back. The
         * previous one is closed, its turn being over.
         */
        void useFor(NaruInteraction next, NaruSession session) {
            NaruInteraction target = next instanceof NaruTerminalInteraction ? null : next;
            NaruInteraction previous = delegate;
            if (target == previous) {
                return;
            }
            delegate = target;
            if (previous != null) previous.close();
            if (target != null) target.open(session);
        }

        public void requestInput(NaruInputRequest request) {
            events.emit(NaruTurnEvent.Kind.INPUT_REQUESTED,
                    new NaruPendingInput(request.task().id(), request.requestId(), request.prompt() == null ? "" : request.prompt().toString())
                            .toElement()
            );
            // Backend handles answer requests through submit(), so do not hand them to a
            // terminal or a legacy input listener that could block or cancel them.
            inputHook.accept(request);
        }

        public void write(NaruLogMode mode, NMsg message) {
            StringBuilder b = events.fragments.remove(mode);
            if (b != null && b.length() > 0) {
                if (streaming) events.emit(NaruTurnEvent.Kind.CHUNK,
                        NaruStreamChunkData.of(chunkKind(mode), "", chunkIndex.incrementAndGet()).asComplete(true).toElement());
                else message = NMsg.ofC("%s%s", b, message);
            }
            events.emit(NaruTurnEvent.Kind.LOG, new NMsgSnapshot(message).toElement());
            if (delegate != null) delegate.write(mode, message);
        }

        public void writeStream(NaruLogMode mode, NMsg fragment, boolean end) {
            StringBuilder b = events.fragments.computeIfAbsent(mode, x -> new StringBuilder());
            b.append(fragment);
            if (streaming) events.emit(NaruTurnEvent.Kind.CHUNK,
                    new NaruStreamChunkData(chunkKind(mode), fragment.toString(), chunkIndex.incrementAndGet(), null, null, end).toElement());
            if (end) {
                events.fragments.remove(mode);
                if (!streaming) events.emit(NaruTurnEvent.Kind.LOG, NMsgSnapshot.of(NMsg.ofC("%s", b)).toElement());
            }
            if (delegate != null) delegate.writeStream(mode, fragment, end);
        }

        public void close() {
            closed = true;
            if (delegate != null) delegate.close();
        }

        public void onHibernate() {
            if (delegate != null) delegate.onHibernate();
        }

        /**
         * Tool-call reports pass straight through to whatever is underneath, and are also
         * published as turn events so a backend host gets the same lifecycle the desktop host
         * reads off its interaction.
         */
        public void reportToolCall(NaruToolCallEvent event) {
            events.emit(NaruTurnEvent.Kind.TOOL_CALL, event.toElement());
            if (delegate != null) delegate.reportToolCall(event);
        }

        @Override
        public void write(NaruLogMode mode, NMsg message, long taskId) {
            if (delegate != null) delegate.write(mode, message, taskId);
            else write(mode, message);
        }

        @Override
        public void writeStream(NaruLogMode mode, NMsg fragment, boolean end, long taskId) {
            if (delegate != null) delegate.writeStream(mode, fragment, end, taskId);
            else writeStream(mode, fragment, end);
        }

        private final AtomicInteger chunkIndex = new AtomicInteger();

        private static NaruChunkKind chunkKind(NaruLogMode mode) {
            return mode == NaruLogMode.MODEL_THINKING ? NaruChunkKind.THINKING : NaruChunkKind.ANSWER;
        }
    }
}
