package net.thevpc.naru.api.server;

import net.thevpc.naru.api.agent.NaruInput;
import net.thevpc.naru.api.agent.NaruInteraction;
import net.thevpc.naru.api.agent.NaruLogMode;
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
import java.util.HashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Lightweight IDE adapter: newline-delimited JSON-RPC over stdio for editor extensions
 * (VS Code, JetBrains, etc.) that want a direct embedded assistant rather than the HTTP
 * server or ACP.
 *
 * <p>Methods: {@code initialize}, {@code session/new}, {@code chat} (also
 * {@code session/prompt}) with optional editor {@code context} ({@code file},
 * {@code languageId}, {@code selection}, {@code selectionText}, {@code content}) and
 * base64 {@code images}, {@code session/cancel}, {@code session/list}, and {@code ping}.
 * Chats run on worker threads so cancellation notifications are read while a turn is
 * still executing.
 */
public final class NaruIdeAdapter {

    private final NaruWorkspace workspace;
    private final NaruModelConfig model;
    private final JsonRpcStdio rpc;
    private final Map<String, String> sessions = new ConcurrentHashMap<>();
    private final Map<String, ActiveRun> active = new ConcurrentHashMap<>();
    private final List<Thread> workers = new CopyOnWriteArrayList<>();

    private static final class ActiveRun {
        volatile boolean cancelled;
        volatile boolean cancelSent;
        volatile NaruTurn turn;
    }

    public NaruIdeAdapter(NaruWorkspace workspace, NaruModelConfig model, InputStream in, OutputStream out) {
        if (workspace == null) throw new IllegalArgumentException("workspace is required");
        this.workspace = workspace;
        this.model = model;
        this.rpc = new JsonRpcStdio(in, out);
    }

    public void run() throws Exception {
        try {
            NObjectElement message;
            while ((message = rpc.read()) != null) {
                handle(message);
            }
        } finally {
            for (ActiveRun run : active.values()) requestCancel(run);
            for (Thread worker : workers) {
                try {
                    worker.join(TimeUnit.SECONDS.toMillis(2));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private void handle(NObjectElement message) {
        String method = message.getStringValue("method").orNull();
        NElement id = message.get("id").orNull();
        boolean notification = id == null || id.isNull();
        if (method == null) return;
        NObjectElement params = message.getObject("params").orNull();
        try {
            if ("session/cancel".equals(method)) {
                String sessionId = params == null ? null : params.getStringValue("sessionId").orNull();
                boolean cancelled = cancelSession(sessionId);
                if (!notification) {
                    rpc.write(JsonRpcStdio.response(id, NElement.ofObjectBuilder()
                            .set("sessionId", sessionId == null ? "" : sessionId)
                            .set("cancelled", cancelled)
                            .build()));
                }
                return;
            }
            if (notification) return;
            switch (method) {
                case "initialize" -> rpc.write(JsonRpcStdio.response(id, NElement.ofObjectBuilder()
                        .set("name", "naru-ide")
                        .set("version", "1.2.0.0")
                        .set("protocolVersion", 1)
                        .set("capabilities", NElement.ofObjectBuilder()
                                .set("chat", true)
                                .set("sessions", true)
                                .set("images", true)
                                .set("context", true)
                                .set("cancel", true)
                                .build())
                        .build()));
                case "ping" -> rpc.write(JsonRpcStdio.response(id,
                        NElement.ofObjectBuilder().set("pong", true).build()));
                case "session/new", "newSession" -> {
                    String sessionId = "ide-" + UUID.randomUUID();
                    String cwd = params == null ? null : params.getStringValue("cwd").orNull();
                    sessions.put(sessionId, NBlankable.isBlank(cwd) ? "" : cwd);
                    rpc.write(JsonRpcStdio.response(id,
                            NElement.ofObjectBuilder().set("sessionId", sessionId).build()));
                }
                case "session/list" -> {
                    var arr = NElement.ofArrayBuilder();
                    sessions.keySet().stream().sorted().forEach(sid -> {
                        String cwd = sessions.get(sid);
                        arr.add(NElement.ofObjectBuilder().set("sessionId", sid)
                                .set("cwd", cwd == null ? "" : cwd).build());
                    });
                    rpc.write(JsonRpcStdio.response(id, NElement.ofObjectBuilder()
                            .set("sessions", arr.build()).build()));
                }
                case "chat", "session/prompt" -> {
                    if (params == null) {
                        rpc.write(JsonRpcStdio.error(id, -32602, "params are required"));
                        return;
                    }
                    String sessionId = resolveSession(params);
                    if (active.containsKey(sessionId)) {
                        rpc.write(JsonRpcStdio.error(id, -32000, "session is busy: " + sessionId));
                        return;
                    }
                    Thread worker = Thread.ofVirtual().start(() -> {
                        try {
                            chat(id, params, sessionId);
                        } catch (Exception e) {
                            rpc.write(JsonRpcStdio.error(id, -32603,
                                    e.getMessage() == null ? String.valueOf(e) : e.getMessage()));
                        } finally {
                            workers.remove(Thread.currentThread());
                        }
                    });
                    workers.add(worker);
                }
                default -> rpc.write(JsonRpcStdio.error(id, -32601, "method not found: " + method));
            }
        } catch (Exception e) {
            if (!notification) {
                rpc.write(JsonRpcStdio.error(id, -32603,
                        e.getMessage() == null ? String.valueOf(e) : e.getMessage()));
            }
        }
    }

    private String resolveSession(NObjectElement params) {
        String sessionId = params.getStringValue("sessionId").orNull();
        if (NBlankable.isBlank(sessionId)) {
            sessionId = "ide-" + UUID.randomUUID();
            String cwd = params.getStringValue("cwd").orNull();
            sessions.put(sessionId, NBlankable.isBlank(cwd) ? "" : cwd);
        } else if (!sessions.containsKey(sessionId)) {
            String cwd = params.getStringValue("cwd").orNull();
            sessions.put(sessionId, NBlankable.isBlank(cwd) ? "" : cwd);
        }
        return sessionId;
    }

    private boolean cancelSession(String sessionId) {
        ActiveRun run = sessionId == null ? null : active.get(sessionId);
        if (run == null) return false;
        return requestCancel(run);
    }

    private static boolean requestCancel(ActiveRun run) {
        if (run == null) return false;
        run.cancelled = true;
        NaruTurn turn = run.turn;
        if (turn != null && !run.cancelSent) {
            run.cancelSent = true;
            return turn.cancel();
        }
        return run.turn == null;
    }

    private void chat(NElement id, NObjectElement params, String sessionId) throws Exception {
        String text = firstNonBlank(params.getStringValue("text").orNull(),
                params.getStringValue("message").orNull(),
                params.getStringValue("prompt").orNull());
        List<String> images = NaruServerSupport.stringArray(params.get("images").orNull());
        String contextPrefix = contextPrefix(params.get("context").orNull());
        if (NBlankable.isBlank(text) && images.isEmpty()) {
            rpc.write(JsonRpcStdio.error(id, -32602, "text is required"));
            return;
        }
        String prompt = (NBlankable.isBlank(text) ? "Inspect the attached image(s)." : text);
        if (!contextPrefix.isEmpty()) prompt = contextPrefix + "\n\n" + prompt;
        NPath cwd = null;
        String cwdText = sessions.get(sessionId);
        if (!NBlankable.isBlank(cwdText)) {
            try {
                cwd = NPath.of(cwdText).toAbsolute().normalize();
            } catch (RuntimeException ignored) {
            }
        }
        CaptureInteraction interaction = new CaptureInteraction();
        NaruInput input = NaruInput.of(prompt, images);
        String requestId = firstNonBlank(params.getStringValue("requestId").orNull(),
                params.getStringValue("request_id").orNull());
        if (!NBlankable.isBlank(requestId)) input = input.requestId(requestId.trim());
        String idempotencyKey = firstNonBlank(params.getStringValue("idempotencyKey").orNull(),
                params.getStringValue("idempotency_key").orNull());
        if (!NBlankable.isBlank(idempotencyKey)) input = input.idempotencyKey(idempotencyKey.trim());
        ActiveRun run = new ActiveRun();
        if (active.putIfAbsent(sessionId, run) != null) {
            rpc.write(JsonRpcStdio.error(id, -32000, "session is busy: " + sessionId));
            return;
        }
        try {
            NaruTurn turn = NaruServerSupport.submit(workspace, model, sessionId, cwd, input, interaction);
            run.turn = turn;
            if (run.cancelled && !run.cancelSent) {
                run.cancelSent = true;
                turn.cancel();
            }
            NaruTurnResult result = awaitTurn(run, turn);
            if (result != null && result.failure() != null) {
                rpc.write(JsonRpcStdio.error(id, -32603,
                        result.failure().getMessage() == null ? String.valueOf(result.failure()) : result.failure().getMessage()));
                return;
            }
            var pending = NElement.ofArrayBuilder();
            for (net.thevpc.naru.api.agent.NaruPendingInput p : NaruServerSupport.userFacingPendingInputs(
                    result == null ? null : result.pendingInputs())) {
                pending.add(NaruServerSupport.pendingInputElement(p));
            }
            rpc.write(JsonRpcStdio.response(id, NElement.ofObjectBuilder()
                    .set("sessionId", sessionId)
                    .set("answer", interaction.answer())
                    .set("status", result == null || result.status() == null ? "COMPLETED" : result.status().name())
                    .set("pendingInputs", pending.build())
                    .build()));
        } finally {
            active.remove(sessionId, run);
        }
    }

    private static NaruTurnResult awaitTurn(ActiveRun run, NaruTurn turn) throws Exception {
        CompletableFuture<NaruTurnResult> future = turn.result();
        while (true) {
            try {
                return future.get(100, TimeUnit.MILLISECONDS);
            } catch (TimeoutException ignored) {
                if (run.cancelled && !run.cancelSent) {
                    run.cancelSent = true;
                    turn.cancel();
                }
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof Exception ex) throw ex;
                throw e;
            }
        }
    }

    private static String contextPrefix(NElement contextEl) {
        NObjectElement c = contextEl == null ? null : contextEl.asObject().orNull();
        if (c == null) return "";
        String file = c.getStringValue("file").orNull();
        String language = c.getStringValue("languageId").orNull();
        String selection = firstNonBlank(c.getStringValue("selectionText").orNull(),
                c.getStringValue("selection").orNull());
        String content = c.getStringValue("content").orNull();
        if (NBlankable.isBlank(file) && NBlankable.isBlank(selection) && NBlankable.isBlank(content)) {
            return "";
        }
        StringBuilder sb = new StringBuilder("[IDE context");
        if (!NBlankable.isBlank(file)) sb.append(" file=").append(file.trim());
        if (!NBlankable.isBlank(language)) sb.append(" language=").append(language.trim());
        sb.append("]");
        if (!NBlankable.isBlank(selection)) {
            sb.append("\nSelection:\n```\n").append(clip(selection, 12_000)).append("\n```");
        } else if (!NBlankable.isBlank(content)) {
            sb.append("\nFile content:\n```\n").append(clip(content, 12_000)).append("\n```");
        }
        return sb.toString();
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "\n... [truncated]";
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (!NBlankable.isBlank(v)) return v;
        }
        return null;
    }

    private static final class CaptureInteraction implements NaruInteraction {
        private final StringBuilder answer = new StringBuilder();
        private boolean streamed;

        @Override
        public synchronized void write(NaruLogMode mode, NMsg message) {
            if (mode == NaruLogMode.MODEL_RESPONSE && !streamed) {
                answer.append(NText.of(message).filteredText());
            }
        }

        @Override
        public synchronized void writeStream(NaruLogMode mode, NMsg fragment, boolean end) {
            if (mode == NaruLogMode.MODEL_RESPONSE) {
                streamed = true;
                answer.append(NText.of(fragment).filteredText());
            }
        }

        synchronized String answer() {
            return answer.toString().trim();
        }
    }
}
