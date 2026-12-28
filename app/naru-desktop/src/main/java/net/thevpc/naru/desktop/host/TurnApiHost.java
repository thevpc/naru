package net.thevpc.naru.desktop.host;

import net.thevpc.naru.api.agent.NaruInput;
import net.thevpc.naru.api.agent.NaruInputRequest;
import net.thevpc.naru.api.agent.NaruLogMode;
import net.thevpc.naru.api.agent.NaruPendingInput;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruSessionBuilder;
import net.thevpc.naru.api.agent.NaruSessionHandle;
import net.thevpc.naru.api.agent.NaruSessionListener;
import net.thevpc.naru.api.agent.NaruSessionNameSource;
import net.thevpc.naru.api.agent.NaruTurn;
import net.thevpc.naru.api.agent.NaruTurnEvent;
import net.thevpc.naru.api.agent.NaruTurnEventListener;
import net.thevpc.naru.api.agent.NaruTurnResult;
import net.thevpc.naru.api.scheduler.NaruEvent;
import net.thevpc.naru.api.scheduler.NaruTaskStatus;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.text.NMsgSnapshot;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Desktop host backed by the public turn API ({@link NaruSessionHandle}) instead of holding a
 * live {@link NaruSession} directly. It keeps the same {@link TranscriptEvent} output seam as
 * {@link InteractionHost}: it extends that class so one widget suite can consume both hosts.
 *
 * <p>Handles deliver ordinary output, streaming fragments and tool-call reports to the configured
 * {@code NaruInteraction}; this host receives those through the inherited
 * {@link InteractionHost} methods with modes and task ids intact. Turn events supply the pieces the
 * raw interaction callback cannot: input requests, turn errors and the hibernate boundary.
 *
 * <p>Use {@link #build(NaruSessionBuilder)} to configure the builder with this host
 * ({@code interaction}, {@code listener}, {@code sessionListener}) and build its
 * {@link NaruSessionHandle}. Input requests are exposed as normal {@link NaruInputRequest}s; a
 * delivery is submitted back through the handle with the request id so the turn engine matches it
 * to the parked task, preserving its FIFO/INTERRUPT/idempotency rules.
 */
public final class TurnApiHost extends InteractionHost implements NaruTurnEventListener, NaruSessionListener {

    private final AtomicReference<NaruSessionHandle> handle = new AtomicReference<>();
    private final AtomicReference<NaruSession> liveSession = new AtomicReference<>();
    private volatile NaruSessionListener sessionListener;

    public TurnApiHost(Listener listener) {
        super("turn-api", DEFAULT_CAPACITY, listener);
    }

    public TurnApiHost() {
        this(null);
    }

    /**
     * Configure {@code builder} to use this host and build the handle. The caller can then
     * submit through {@link #submit(String)} / {@link #submit(NaruInput)}.
     */
    public NaruSessionHandle build(NaruSessionBuilder builder) {
        if (builder == null) {
            throw new IllegalArgumentException("builder is required");
        }
        NaruSessionHandle existing = handle.get();
        if (existing != null) {
            throw new IllegalStateException("this TurnApiHost already built a handle");
        }
        NaruSessionHandle built = builder
                .interaction(this)
                .listener(this)
                .sessionListener(this)
                .buildHandle();
        if (!handle.compareAndSet(null, built)) {
            throw new IllegalStateException("this TurnApiHost already built a handle");
        }
        return built;
    }

    /** Attach a pre-built handle (used when a host wraps a handle created by a backend). */
    public void attach(NaruSessionHandle handle) {
        if (!this.handle.compareAndSet(null, handle)) {
            throw new IllegalStateException("this TurnApiHost already has a handle");
        }
    }

    public NaruSessionHandle handle() {
        return handle.get();
    }

    /** Forward session lifecycle/task/message callbacks to the host model. */
    public void setSessionListener(NaruSessionListener listener) {
        this.sessionListener = listener;
    }

    /**
     * Activate/start the handle eagerly so a desktop host can observe the live session before the
     * first user turn. This is the TurnApiHost counterpart of building a normal session.
     */
    public NaruSession openSession() {
        NaruSessionHandle h = handle.get();
        if (h == null) {
            throw new IllegalStateException("no NaruSessionHandle is attached to this host");
        }
        NaruSession session = h.openSession();
        if (session != null) {
            liveSession.set(session);
        }
        return session;
    }

    @Override
    public void open(NaruSession session) {
        super.open(session);
        if (session != null) {
            liveSession.set(session);
        }
    }

    @Override
    public void onResume(NaruSession session) {
        super.onResume(session);
        if (session != null) {
            liveSession.set(session);
        }
    }

    /** The currently loaded backend session, or null before activation/after stop. */
    public NaruSession liveSession() {
        return liveSession.get();
    }

    public NaruTurn submit(String text) {
        return submit(NaruInput.of(text));
    }

    public NaruTurn submit(NaruInput input) {
        NaruSessionHandle h = handle.get();
        if (h == null) {
            throw new IllegalStateException("no NaruSessionHandle is attached to this host");
        }
        return h.submit(input);
    }

    // ── turn events ───────────────────────────────────────────────────────────

    @Override
    public void onEvent(NaruTurnEvent event) {
        if (event == null) {
            return;
        }
        switch (event.kind()) {
            case INPUT_REQUESTED -> handleInputRequested(event.payload());
            case ERROR -> handleError(event.payload());
            case HIBERNATING -> onHibernate();
            // CHUNK/LOG/TOOL_CALL are also delivered through the interaction delegate with
            // mode and task id, so consuming them here would duplicate the card. HIBERNATED
            // leaves the host usable for the next submit; MESSAGE_COMPLETE is durably replayed
            // by the store rather than invented as transcript text.
            case CHUNK, LOG, TOOL_CALL, HIBERNATED, MESSAGE_COMPLETE -> {
            }
        }
    }

    private void handleInputRequested(net.thevpc.nuts.elem.NElement payload) {
        NaruPendingInput pending = NaruPendingInput.of(payload).orNull();
        if (pending == null) {
            return;
        }
        requestInput(new TurnInputRequest(pending));
    }

    private void handleError(net.thevpc.nuts.elem.NElement payload) {
        NMsgSnapshot snapshot = payload == null ? null : NMsgSnapshot.of(payload).orNull();
        if (snapshot != null) {
            write(NaruLogMode.AGENT_RESPONSE, snapshot.toMsg());
        }
    }

    // ── session listener: capture the live session only for task lookup ──────

    @Override
    public void onEventAppended(NaruEvent newEvent) {
        NaruSessionListener l = sessionListener;
        if (l != null) {
            l.onEventAppended(newEvent);
        }
    }

    @Override
    public void sessionStarted(NaruSession session) {
        if (session != null) {
            liveSession.set(session);
        }
        NaruSessionListener l = sessionListener;
        if (l != null) {
            l.sessionStarted(session);
        }
    }

    @Override
    public void sessionStopped(NaruSession session) {
        NaruSession current = liveSession.get();
        if (current == session) {
            liveSession.compareAndSet(current, null);
        }
        NaruSessionListener l = sessionListener;
        if (l != null) {
            l.sessionStopped(session);
        }
    }

    @Override
    public void onSessionReloaded(NaruSession session) {
        if (session != null) {
            liveSession.set(session);
        }
        NaruSessionListener l = sessionListener;
        if (l != null) {
            l.onSessionReloaded(session);
        }
    }

    @Override
    public void onSessionRenamed(NaruSession session, String oldName, String newName,
                                 NaruSessionNameSource source) {
        NaruSessionListener l = sessionListener;
        if (l != null) {
            l.onSessionRenamed(session, oldName, newName, source);
        }
    }

    @Override
    public void onTaskStatusChanged(NaruTask task, NaruTaskStatus oldStatus, NaruTaskStatus newStatus) {
        NaruSessionListener l = sessionListener;
        if (l != null) {
            l.onTaskStatusChanged(task, oldStatus, newStatus);
        }
    }

    @Override
    public void onMessageComplete(long taskId, String cursor) {
        NaruSessionListener l = sessionListener;
        if (l != null) {
            l.onMessageComplete(taskId, cursor);
        }
    }

    @Override
    public void onToolTagsChanged(NaruTask task) {
        NaruSessionListener l = sessionListener;
        if (l != null) {
            l.onToolTagsChanged(task);
        }
    }

    @Override
    public void onToolExclusionsChanged(NaruTask task) {
        NaruSessionListener l = sessionListener;
        if (l != null) {
            l.onToolExclusionsChanged(task);
        }
    }

    private NaruTask liveTask(long taskId) {
        NaruSession session = liveSession.get();
        if (session == null) {
            return null;
        }
        try {
            return session.findTask(taskId).orNull();
        } catch (RuntimeException stopped) {
            return null;
        }
    }

    /**
     * Answering a turn-API input request becomes a new handle submission with the same request id;
     * the handle engine owns delivery, idempotency and FIFO. Cancelling cancels the parked task.
     */
    private final class TurnInputRequest implements NaruInputRequest {
        private final long taskId;
        private final String requestId;
        private final String prompt;
        private final AtomicBoolean answered = new AtomicBoolean();

        TurnInputRequest(NaruPendingInput pending) {
            this.taskId = pending.taskId();
            this.requestId = pending.requestId();
            this.prompt = pending.prompt() == null ? "" : pending.prompt();
        }

        @Override
        public NMsg prompt() {
            return NMsg.ofC("%s", prompt);
        }

        @Override
        public NaruTask task() {
            NaruTask task = liveTask(taskId);
            if (task == null) {
                throw new IllegalStateException("task #" + taskId + " is not live in this turn host");
            }
            return task;
        }

        @Override
        public String requestId() {
            return requestId;
        }

        @Override
        public void deliver(String line) {
            deliver(line, (String) null);
        }

        @Override
        public void deliver(String line, String idempotencyKey) {
            deliver(line, java.util.List.of(), idempotencyKey);
        }

        @Override
        public void deliver(String line, java.util.List<String> images, String idempotencyKey) {
            if (!answered.compareAndSet(false, true)) {
                return;
            }
            NaruInput input = new NaruInput(line == null ? "" : line, requestId, idempotencyKey, images);
            try {
                NaruTurn turn = submit(input);
                if (turn != null && turn.result() != null) {
                    turn.result().whenComplete((result, error) -> {
                        if (error != null) {
                            write(NaruLogMode.AGENT_RESPONSE, NMsg.ofC("turn failed: %s", error).asError());
                        } else if (result != null && result.failure() != null) {
                            write(NaruLogMode.AGENT_RESPONSE,
                                    NMsg.ofC("turn failed: %s", result.failure()).asError());
                        }
                    });
                }
            } catch (RuntimeException ex) {
                write(NaruLogMode.AGENT_RESPONSE,
                        NMsg.ofC("could not answer turn input: %s", ex.getMessage()).asError());
            }
        }

        @Override
        public void cancel(String reason) {
            if (!answered.compareAndSet(false, true)) {
                return;
            }
            NaruTask task = liveTask(taskId);
            if (task != null) {
                try {
                    task.cancel(reason);
                } catch (RuntimeException ignored) {
                    // already gone; cancel is best-effort when the session is stopping
                }
            }
        }
    }
}
