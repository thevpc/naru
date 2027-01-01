package net.thevpc.naru.api.server;

import net.thevpc.naru.api.access.NaruApprovalBroker;
import net.thevpc.naru.api.access.NaruApprovalTicket;
import net.thevpc.naru.api.agent.NaruInput;
import net.thevpc.naru.api.agent.NaruInputRequest;
import net.thevpc.naru.api.agent.NaruInteraction;
import net.thevpc.naru.api.agent.NaruLogMode;
import net.thevpc.naru.api.agent.NaruPendingInput;
import net.thevpc.naru.api.agent.NaruReplayItem;
import net.thevpc.naru.api.agent.NaruRole;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruSessionHistory;
import net.thevpc.naru.api.agent.NaruToolCallEvent;
import net.thevpc.naru.api.agent.NaruTranscriptReplay;
import net.thevpc.naru.api.agent.NaruTurn;
import net.thevpc.naru.api.agent.NaruTurnResult;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.text.NText;
import net.thevpc.nuts.util.NBlankable;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Agent Client Protocol (ACP) adapter over stdio.
 *
 * <p>Implements the ACP JSON-RPC methods used by editor clients: {@code initialize},
 * {@code session/new}, {@code session/load}, {@code session/prompt} and
 * {@code session/cancel}, streaming the
 * model answer as {@code session/update} / {@code agent_message_chunk} notifications and
 * accepting text plus image prompt content blocks. The adapter is transport-only: all
 * durability, tools and permissions stay in the NARU session engine.
 */
public final class NaruAcpAdapter {

    private final NaruWorkspace workspace;
    private final NaruModelConfig model;
    private final JsonRpcStdio rpc;
    private final Map<String, SessionState> sessions = new ConcurrentHashMap<>();
    private final Map<String, ActiveRun> active = new ConcurrentHashMap<>();
    private final List<Thread> workers = new CopyOnWriteArrayList<>();

    private record SessionState(String id, NPath cwd) {
    }

    private static final class ActiveRun {
        volatile boolean cancelled;
        volatile NaruTurn turn;
    }

    public NaruAcpAdapter(NaruWorkspace workspace, NaruModelConfig model, InputStream in, OutputStream out) {
        if (workspace == null) throw new IllegalArgumentException("workspace is required");
        this.workspace = workspace;
        this.model = model;
        this.rpc = new JsonRpcStdio(in, out);
    }

    public void run() throws Exception {
        try {
            NObjectElement message;
            while ((message = rpc.read()) != null) {
                handleMessage(message);
            }
        } finally {
            for (String id : new ArrayList<>(active.keySet())) {
                ActiveRun run = active.remove(id);
                if (run != null && run.turn != null) run.turn.disconnect();
            }
            for (Thread worker : workers) {
                try {
                    worker.join(TimeUnit.SECONDS.toMillis(2));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private void handleMessage(NObjectElement message) {
        String method = message.getStringValue("method").orNull();
        NElement id = message.get("id").orNull();
        boolean notification = id == null || id.isNull();
        if (method == null) return;
        if (notification) {
            if ("session/cancel".equals(method)) {
                NObjectElement params = message.getObject("params").orNull();
                String sessionId = params == null ? null : params.getStringValue("sessionId").orNull();
                ActiveRun run = sessionId == null ? null : active.get(sessionId);
                if (run != null) {
                    run.cancelled = true;
                    if (run.turn != null) run.turn.cancel();
                }
            }
            return;
        }
        switch (method) {
            case "initialize" -> initialize(id, message.getObject("params").orNull());
            case "session/new" -> sessionNew(id, message.getObject("params").orNull());
            case "session/load" -> sessionLoad(id, message.getObject("params").orNull());
            case "session/inputs" -> sessionInputs(id, message.getObject("params").orNull());
            case "session/approvals" -> sessionApprovals(id, message.getObject("params").orNull());
            case "session/approval/decide" -> sessionApprovalDecide(id, message.getObject("params").orNull());
            case "authenticate" -> rpc.write(JsonRpcStdio.response(id, NElement.ofObjectBuilder().build()));
            case "session/prompt" -> {
                NObjectElement params = message.getObject("params").orNull();
                Thread worker = Thread.ofVirtual().start(() -> handlePrompt(id, params));
                workers.add(worker);
            }
            default -> rpc.write(JsonRpcStdio.error(id, -32601, "method not found: " + method));
        }
    }

    private void initialize(NElement id, NObjectElement params) {
        NElement result = NElement.ofObjectBuilder()
                .set("protocolVersion", params == null
                        ? 1 : params.getIntValue("protocolVersion").orElse(1))
                .set("agentCapabilities", NElement.ofObjectBuilder()
                        .set("loadSession", true)
                        .set("promptCapabilities", NElement.ofObjectBuilder()
                                .set("image", true)
                                .set("audio", false)
                                .set("embeddedContext", true)
                                .build())
                        .set("mcpCapabilities", NElement.ofObjectBuilder()
                                .set("http", true)
                                .set("sse", true)
                                .build())
                        .build())
                .set("agentInfo", NElement.ofObjectBuilder()
                        .set("name", "naru")
                        .set("title", "NARU")
                        .set("version", "1.2.0.0")
                        .build())
                .set("authMethods", NElement.ofArrayBuilder().build())
                .build();
        rpc.write(JsonRpcStdio.response(id, result));
    }

    private void sessionNew(NElement id, NObjectElement params) {
        String cwd = params == null ? null : params.getStringValue("cwd").orNull();
        if (NBlankable.isBlank(cwd)) {
            cwd = workspace.projectDirectory() == null ? System.getProperty("user.dir", ".")
                    : workspace.projectDirectory().toString();
        }
        NPath dir;
        try {
            dir = NPath.of(cwd).toAbsolute().normalize();
        } catch (RuntimeException e) {
            rpc.write(JsonRpcStdio.error(id, -32602, "invalid cwd: " + e.getMessage()));
            return;
        }
        String sessionId = "acp-" + UUID.randomUUID();
        sessions.put(sessionId, new SessionState(sessionId, dir));
        rpc.write(JsonRpcStdio.response(id, NElement.ofObjectBuilder().set("sessionId", sessionId).build()));
    }

    private void sessionLoad(NElement id, NObjectElement params) {
        String sessionId = params == null ? null : params.getStringValue("sessionId").orNull();
        if (NBlankable.isBlank(sessionId)) {
            rpc.write(JsonRpcStdio.error(id, -32602, "sessionId is required"));
            return;
        }
        List<NaruSessionHistory.TaskMessages> history = NaruSessionHistory.read(workspace, sessionId);
        boolean known = !history.isEmpty();
        if (!known) {
            try {
                for (var info : workspace.sessionCatalog().list()) {
                    if (info != null && sessionId.equals(info.getUuid())) {
                        known = true;
                        break;
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
        if (!known) {
            rpc.write(JsonRpcStdio.error(id, -32602, "unknown session: " + sessionId));
            return;
        }
        String cwd = params.getStringValue("cwd").orNull();
        if (NBlankable.isBlank(cwd)) {
            cwd = workspace.projectDirectory() == null ? System.getProperty("user.dir", ".")
                    : workspace.projectDirectory().toString();
        }
        NPath dir;
        try {
            dir = NPath.of(cwd).toAbsolute().normalize();
        } catch (RuntimeException e) {
            rpc.write(JsonRpcStdio.error(id, -32602, "invalid cwd: " + e.getMessage()));
            return;
        }
        sessions.put(sessionId, new SessionState(sessionId, dir));
        for (NaruSessionHistory.TaskMessages task : history) {
            for (NaruReplayItem item : NaruTranscriptReplay.replay(task.taskId(), task.messages())) {
                if (item.isToolCall()) {
                    NaruToolCallEvent tc = item.toolCall();
                    String status = tc.kind() == NaruToolCallEvent.Kind.RESULT ? "completed"
                            : tc.kind() == NaruToolCallEvent.Kind.FAILED ? "failed"
                            : tc.kind() == NaruToolCallEvent.Kind.PARKED ? "pending" : "in_progress";
                    rpc.write(JsonRpcStdio.notification("session/update", NElement.ofObjectBuilder()
                            .set("sessionId", sessionId)
                            .set("update", NElement.ofObjectBuilder()
                                    .set("sessionUpdate", "tool_call")
                                    .set("toolCallId", tc.callId() == null ? "tool-" + task.taskId() : tc.callId())
                                    .set("title", tc.toolName() == null ? "tool" : tc.toolName())
                                    .set("status", status)
                                    .build())
                            .build()));
                    continue;
                }
                if (item.text() == null || item.mode() == NaruLogMode.PROGRESS) continue;
                String text = NText.of(item.text()).filteredText();
                if (text.isEmpty()) continue;
                boolean user = item.message() != null && item.message().getRole() == NaruRole.user;
                String kind = user ? "user_message_chunk"
                        : item.mode() == NaruLogMode.MODEL_THINKING ? "agent_thought_chunk"
                        : "agent_message_chunk";
                rpc.write(JsonRpcStdio.notification("session/update", NElement.ofObjectBuilder()
                        .set("sessionId", sessionId)
                        .set("update", NElement.ofObjectBuilder()
                                .set("sessionUpdate", kind)
                                .set("content", NElement.ofObjectBuilder()
                                        .set("type", "text")
                                        .set("text", text)
                                        .build())
                                .build())
                        .build()));
            }
        }
        rpc.write(JsonRpcStdio.response(id,
                NElement.ofObjectBuilder().set("sessionId", sessionId).build()));
    }

    private SessionState requireSessionState(NElement id, NObjectElement params, String method) {
        String sessionId = params == null ? null : params.getStringValue("sessionId").orNull();
        SessionState state = sessionId == null ? null : sessions.get(sessionId);
        if (state == null) {
            rpc.write(JsonRpcStdio.error(id, -32602, "unknown session: " + sessionId));
            return null;
        }
        return state;
    }

    private void sessionInputs(NElement id, NObjectElement params) {
        SessionState state = requireSessionState(id, params, "session/inputs");
        if (state == null) return;
        NaruSession live = NaruServerSupport.openSession(workspace, model, state.id(), state.cwd());
        var arr = NElement.ofArrayBuilder();
        for (NaruPendingInput p : NaruServerSupport.userFacingPendingInputs(live.pendingInputs())) {
            arr.add(NaruServerSupport.pendingInputElement(p));
        }
        rpc.write(JsonRpcStdio.response(id, NElement.ofObjectBuilder()
                .set("sessionId", state.id())
                .set("pendingInputs", arr.build())
                .build()));
    }

    private void sessionApprovals(NElement id, NObjectElement params) {
        SessionState state = requireSessionState(id, params, "session/approvals");
        if (state == null) return;
        NaruSession live = NaruServerSupport.openSession(workspace, model, state.id(), state.cwd());
        NaruApprovalBroker broker = NaruApprovalBroker.of(live);
        var arr = NElement.ofArrayBuilder();
        if (broker != null) {
            for (NaruApprovalTicket ticket : broker.tickets()) {
                if (ticket != null) arr.add(ticket.toElement());
            }
        }
        rpc.write(JsonRpcStdio.response(id, NElement.ofObjectBuilder()
                .set("sessionId", state.id())
                .set("available", broker != null)
                .set("tickets", arr.build())
                .build()));
    }

    private void sessionApprovalDecide(NElement id, NObjectElement params) {
        SessionState state = requireSessionState(id, params, "session/approval/decide");
        if (state == null) return;
        String ticketId = params == null ? null : params.getStringValue("ticket").orNull();
        if (NBlankable.isBlank(ticketId)) ticketId = params == null ? null : params.getStringValue("id").orNull();
        if (NBlankable.isBlank(ticketId)) {
            rpc.write(JsonRpcStdio.error(id, -32602, "ticket is required"));
            return;
        }
        Boolean approve = params.get("approve").orNull() == null ? null : params.getBooleanValue("approve").orNull();
        if (approve == null) {
            String decision = params.getStringValue("decision").orNull();
            if (decision != null) {
                approve = "approve".equalsIgnoreCase(decision.trim())
                        || "allow".equalsIgnoreCase(decision.trim());
            }
        }
        if (approve == null) {
            rpc.write(JsonRpcStdio.error(id, -32602, "approve (true/false) is required"));
            return;
        }
        boolean always = Boolean.TRUE.equals(params.getBooleanValue("always").orNull());
        NaruSession live = NaruServerSupport.openSession(workspace, model, state.id(), state.cwd());
        NaruApprovalBroker broker = NaruApprovalBroker.of(live);
        if (broker == null) {
            rpc.write(JsonRpcStdio.error(id, -32000, "approvals extension is not installed"));
            return;
        }
        try {
            NaruApprovalTicket updated = broker.decide(ticketId.trim(), approve, always);
            rpc.write(JsonRpcStdio.response(id, NElement.ofObjectBuilder()
                    .set("sessionId", state.id())
                    .set("ticket", updated.toElement())
                    .build()));
        } catch (IllegalArgumentException e) {
            rpc.write(JsonRpcStdio.error(id, -32602, e.getMessage()));
        }
    }

    private void handlePrompt(NElement id, NObjectElement params) {
        String sessionId = params == null ? null : params.getStringValue("sessionId").orNull();
        SessionState state = sessionId == null ? null : sessions.get(sessionId);
        if (state == null) {
            rpc.write(JsonRpcStdio.error(id, -32602, "unknown session: " + sessionId));
            return;
        }
        List<String> textParts = new ArrayList<>();
        List<String> images = new ArrayList<>();
        NElement promptEl = params.get("prompt").orNull();
        if (promptEl != null && promptEl.isAnyArray()) {
            for (NElement blockEl : promptEl.asArray().get()) {
                NObjectElement block = blockEl.asObject().orNull();
                if (block == null) continue;
                String type = block.getStringValue("type").orNull();
                if ("text".equals(type)) {
                    String t = block.getStringValue("text").orNull();
                    if (t != null) textParts.add(t);
                } else if ("image".equals(type)) {
                    String data = block.getStringValue("data").orNull();
                    if (!NBlankable.isBlank(data)) images.add(data);
                } else if ("resource".equals(type) || "resource_link".equals(type)) {
                    NElement resource = block.get("resource").orNull();
                    NObjectElement r = resource == null ? null : resource.asObject().orNull();
                    String uri = r == null ? block.getStringValue("uri").orNull() : r.getStringValue("uri").orNull();
                    String text = r == null ? null : r.getStringValue("text").orNull();
                    if (!NBlankable.isBlank(text)) textParts.add(text);
                    else if (!NBlankable.isBlank(uri)) textParts.add("[resource " + uri + "]");
                }
            }
        }
        String text = String.join("\n", textParts);
        if (text.isBlank() && !images.isEmpty()) text = "Inspect the attached image(s).";
        if (text.isBlank() && images.isEmpty()) {
            rpc.write(JsonRpcStdio.error(id, -32602, "prompt is empty"));
            return;
        }
        ActiveRun run = new ActiveRun();
        active.put(sessionId, run);
        AtomicBoolean responded = new AtomicBoolean();
        try {
            AcpInteraction interaction = new AcpInteraction(rpc, sessionId);
            NaruTurn turn = NaruServerSupport.submit(workspace, model, sessionId, state.cwd(),
                    NaruInput.of(text, images), interaction);
            run.turn = turn;
            if (run.cancelled) turn.cancel();
            var future = turn.result();
            while (true) {
                if (run.cancelled) {
                    if (responded.compareAndSet(false, true)) {
                        rpc.write(JsonRpcStdio.response(id,
                                NElement.ofObjectBuilder().set("stopReason", "cancelled").build()));
                    }
                    return;
                }
                try {
                    NaruTurnResult result = future.get(100, TimeUnit.MILLISECONDS);
                    if (!responded.compareAndSet(false, true)) return;
                    if (result != null && result.failure() != null) {
                        rpc.write(JsonRpcStdio.error(id, -32603, String.valueOf(result.failure().getMessage())));
                        return;
                    }
                    for (NaruPendingInput pending : NaruServerSupport.userFacingPendingInputs(
                            result == null ? null : result.pendingInputs())) {
                        if (pending.prompt() != null && !pending.prompt().isBlank()) {
                            interaction.question(pending.prompt());
                        }
                    }
                    String stop = result != null && result.status() == net.thevpc.naru.api.agent.NaruTurnStatus.INTERRUPTED
                            ? "cancelled" : "end_turn";
                    rpc.write(JsonRpcStdio.response(id,
                            NElement.ofObjectBuilder().set("stopReason", stop).build()));
                    return;
                } catch (java.util.concurrent.TimeoutException ignored) {
                    // keep waiting, polling the cancel flag
                } catch (java.util.concurrent.ExecutionException e) {
                    if (responded.compareAndSet(false, true)) {
                        Throwable cause = e.getCause() == null ? e : e.getCause();
                        rpc.write(JsonRpcStdio.error(id, -32603,
                                cause.getMessage() == null ? String.valueOf(cause) : cause.getMessage()));
                    }
                    return;
                }
            }
        } catch (Exception e) {
            if (responded.compareAndSet(false, true)) {
                rpc.write(JsonRpcStdio.error(id, -32603,
                        e.getMessage() == null ? String.valueOf(e) : e.getMessage()));
            }
        } finally {
            active.remove(sessionId, run);
            workers.remove(Thread.currentThread());
        }
    }

    /** Streams model output as ACP session/update notifications. */
    private static final class AcpInteraction implements NaruInteraction {
        private final JsonRpcStdio rpc;
        private final String sessionId;
        private boolean streamed;
        private boolean sentAny;

        AcpInteraction(JsonRpcStdio rpc, String sessionId) {
            this.rpc = rpc;
            this.sessionId = sessionId;
        }

        private void chunk(String text) {
            if (text == null || text.isEmpty()) return;
            sentAny = true;
            rpc.write(JsonRpcStdio.notification("session/update", NElement.ofObjectBuilder()
                    .set("sessionId", sessionId)
                    .set("update", NElement.ofObjectBuilder()
                            .set("sessionUpdate", "agent_message_chunk")
                            .set("content", NElement.ofObjectBuilder()
                                    .set("type", "text")
                                    .set("text", text)
                                    .build())
                            .build())
                    .build()));
        }

        @Override
        public synchronized void write(NaruLogMode mode, NMsg message) {
            if (mode == NaruLogMode.MODEL_RESPONSE && !streamed) {
                chunk(net.thevpc.nuts.text.NText.of(message).filteredText());
            }
        }

        synchronized void question(String prompt) {
            chunk("\n" + prompt + "\n");
        }

        @Override
        public synchronized void writeStream(NaruLogMode mode, NMsg fragment, boolean end) {
            if (mode == NaruLogMode.MODEL_RESPONSE) {
                streamed = true;
                chunk(net.thevpc.nuts.text.NText.of(fragment).filteredText());
            }
        }

        @Override
        public void requestInput(NaruInputRequest request) {
            // The prompt returns awaiting-input state; interactive approvals remain in the host.
        }

        @Override
        public void reportToolCall(NaruToolCallEvent event) {
            if (event == null) return;
            NObjectElement update = NElement.ofObjectBuilder()
                    .set("sessionUpdate", "tool_call")
                    .set("toolCallId", event.callId() == null ? "tool-" + event.taskId() : event.callId())
                    .set("title", event.toolName() == null ? "tool" : event.toolName())
                    .set("status", event.kind() == NaruToolCallEvent.Kind.RESULT ? "completed"
                            : event.kind() == NaruToolCallEvent.Kind.FAILED ? "failed" : "in_progress")
                    .build();
            rpc.write(JsonRpcStdio.notification("session/update", NElement.ofObjectBuilder()
                    .set("sessionId", sessionId).set("update", update).build()));
        }
    }
}
