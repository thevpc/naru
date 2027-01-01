package net.thevpc.naru.api.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.thevpc.naru.api.access.NaruApprovalBroker;
import net.thevpc.naru.api.access.NaruApprovalTicket;
import net.thevpc.naru.api.agent.NaruPendingInput;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruBusyPolicy;
import net.thevpc.naru.api.agent.NaruInput;
import net.thevpc.naru.api.agent.NaruInteraction;
import net.thevpc.naru.api.agent.NaruLogMode;
import net.thevpc.naru.api.agent.NaruSessionBuilder;
import net.thevpc.naru.api.agent.NaruSessionBusyException;
import net.thevpc.naru.api.agent.NaruSessionHandle;
import net.thevpc.naru.api.agent.NaruTurn;
import net.thevpc.naru.api.agent.NaruTurnResult;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.store.NaruSessionConflictException;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.nuts.elem.NArrayElementBuilder;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NElementWriter;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.text.NText;
import net.thevpc.nuts.util.NOptional;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Minimal authenticated HTTP adapter for durable NARU sessions.
 *
 * <p>Endpoints (all require {@code Authorization: Bearer <token>}):
 * <ul>
 *   <li>{@code GET /health}</li>
 *   <li>{@code GET /sessions}</li>
 *   <li>{@code POST /sessions} with optional JSON {@code {"id":"..."}}</li>
 *   <li>{@code POST /sessions/{id}/turns} with turn text (or JSON
 *       {@code {"text":"...","images":["base64"],"idempotencyKey":"..."}}); add
 *       {@code ?stream=true} or {@code Accept: text/event-stream} for SSE chunk/result
 *       events; the result includes {@code pendingInputs} when the agent asks the user.</li>
 *   <li>{@code GET /sessions/{id}/inputs} and {@code POST /sessions/{id}/inputs} with
 *       {@code {"requestId":"...","text":"..."}} to list and answer human-in-the-loop
 *       questions (including {@code ask_user}).</li>
 *   <li>{@code GET /sessions/{id}/approvals} and
 *       {@code POST /sessions/{id}/approvals/{ticket}} with {@code {"approve":true,"always":false}}
 *       to list and decide permission approval tickets.</li>
 *   <li>{@code POST /sessions/{id}/cancel} to interrupt active/queued turns for the
 *       session and resolve them as {@code INTERRUPTED}.</li>
 * </ul>
 */
public final class NaruHttpTurnServer implements AutoCloseable {

    private final NaruWorkspace workspace;
    private final String token;
    private final NaruModelConfig model;
    private final Set<String> knownSessions = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String, Set<NaruTurn>> activeTurns = new ConcurrentHashMap<>();
    private HttpServer http;
    private ExecutorService executor;

    public NaruHttpTurnServer(NaruWorkspace workspace, String bearerToken, NaruModelConfig model) {
        if (workspace == null) throw new IllegalArgumentException("workspace is required");
        String t = bearerToken;
        if (t == null || t.isBlank()) t = System.getProperty("naru.server.token");
        if (t == null || t.isBlank()) t = System.getenv("NARU_SERVER_TOKEN");
        if (t == null || t.isBlank()) t = workspaceToken(workspace.agentEnv());
        if (t == null || t.isBlank()) t = workspaceToken(workspace.env());
        if (t == null || t.isBlank()) {
            throw new IllegalArgumentException("a bearer token is required (pass it, or set naru.server.token/NARU_SERVER_TOKEN, or workspace server.token)");
        }
        this.workspace = workspace;
        this.token = t.trim();
        this.model = model;
    }

    private static String workspaceToken(net.thevpc.naru.api.agent.NaruEnv env) {
        if (env == null) return null;
        for (String key : List.of("naru.server.token", "server.token")) {
            try {
                NOptional<NElement> v = env.get(key);
                if (v != null && v.isPresent()) {
                    String text = v.get().asStringValue().orNull();
                    if (text != null && !text.isBlank()) return text;
                }
            } catch (RuntimeException ignored) {
            }
        }
        return null;
    }

    public NaruHttpTurnServer start(int port) throws IOException {
        return start("127.0.0.1", port);
    }

    /**
     * Starts the server on an explicit bind address. The default overload binds loopback
     * only; a container or remote web deployment that terminates TLS/authentication in front
     * of NARU can bind {@code 0.0.0.0} here.
     */
    public NaruHttpTurnServer start(String bindAddress, int port) throws IOException {
        if (http != null) throw new IllegalStateException("server already started");
        String host = bindAddress == null || bindAddress.isBlank() ? "127.0.0.1" : bindAddress.trim();
        http = HttpServer.create(new InetSocketAddress(host, port), 0);
        executor = Executors.newVirtualThreadPerTaskExecutor();
        http.setExecutor(executor);
        http.createContext("/", this::handle);
        http.start();
        return this;
    }

    public int port() {
        return http == null ? -1 : http.getAddress().getPort();
    }

    public URI uri() {
        String host = http == null ? "127.0.0.1" : http.getAddress().getHostString();
        if (host == null || host.isBlank() || "0.0.0.0".equals(host) || "::".equals(host)) host = "127.0.0.1";
        return URI.create("http://" + host + ":" + port());
    }

    @Override
    public void close() {
        if (http != null) {
            http.stop(0);
            http = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
            exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Authorization, Content-Type");
            exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            if ("OPTIONS".equals(method)) {
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
                return;
            }
            if (NaruWebAdapter.serves(method, path)) {
                byte[] page = NaruWebAdapter.page().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", NaruWebAdapter.CONTENT_TYPE);
                exchange.sendResponseHeaders(200, page.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(page);
                }
                return;
            }
            if ("GET".equals(method) && "/oauth/callback".equals(path)) {
                oauthCallback(exchange);
                return;
            }
            if (!authorized(exchange)) {
                json(exchange, 401, "error", "unauthorized");
                return;
            }
            if ("GET".equals(method) && "/health".equals(path)) {
                json(exchange, 200, "status", "ok");
                return;
            }
            if ("GET".equals(method) && "/sessions".equals(path)) {
                json(exchange, 200, "sessions", sessionsElement());
                return;
            }
            if ("GET".equals(method) && "/oauth/pending".equals(path)) {
                var arr = NElement.ofArrayBuilder();
                for (NaruOAuthCallbacks.Pending p : NaruOAuthCallbacks.pending()) {
                    arr.add(NElement.ofObjectBuilder()
                            .set("state", p.state())
                            .set("authorizationUrl", p.authorizationUrl())
                            .set("createdAt", p.createdAt().toString())
                            .build());
                }
                jsonElement(exchange, 200, NElement.ofObjectBuilder().set("pending", arr.build()).build());
                return;
            }
            if ("POST".equals(method) && "/sessions".equals(path)) {
                createSession(exchange);
                return;
            }
            if ("POST".equals(method) && path.startsWith("/sessions/") && path.endsWith("/cancel")) {
                String rawId = path.substring("/sessions/".length(), path.length() - "/cancel".length());
                String id = URLDecoder.decode(rawId, StandardCharsets.UTF_8);
                if (!validId(id)) {
                    json(exchange, 400, "error", "invalid session id");
                    return;
                }
                cancelTurns(exchange, id);
                return;
            }
            if ("POST".equals(method) && path.startsWith("/sessions/") && path.endsWith("/turns")) {
                String rawId = path.substring("/sessions/".length(), path.length() - "/turns".length());
                String id = URLDecoder.decode(rawId, StandardCharsets.UTF_8);
                if (!validId(id)) {
                    json(exchange, 400, "error", "invalid session id");
                    return;
                }
                runTurn(exchange, id);
                return;
            }
            if ("POST".equals(method) && path.startsWith("/sessions/") && path.endsWith("/inputs")) {
                String rawId = path.substring("/sessions/".length(), path.length() - "/inputs".length());
                String id = URLDecoder.decode(rawId, StandardCharsets.UTF_8);
                if (!validId(id)) {
                    json(exchange, 400, "error", "invalid session id");
                    return;
                }
                runTurn(exchange, id);
                return;
            }
            if ("GET".equals(method) && path.startsWith("/sessions/") && path.endsWith("/inputs")) {
                String rawId = path.substring("/sessions/".length(), path.length() - "/inputs".length());
                String id = URLDecoder.decode(rawId, StandardCharsets.UTF_8);
                if (!validId(id)) {
                    json(exchange, 400, "error", "invalid session id");
                    return;
                }
                pendingInputs(exchange, id);
                return;
            }
            if ("GET".equals(method) && path.startsWith("/sessions/") && path.endsWith("/approvals")) {
                String rawId = path.substring("/sessions/".length(), path.length() - "/approvals".length());
                String id = URLDecoder.decode(rawId, StandardCharsets.UTF_8);
                if (!validId(id)) {
                    json(exchange, 400, "error", "invalid session id");
                    return;
                }
                approvals(exchange, id);
                return;
            }
            if ("POST".equals(method) && path.startsWith("/sessions/") && path.contains("/approvals/")) {
                int split = path.indexOf("/approvals/");
                String rawId = path.substring("/sessions/".length(), split);
                String id = URLDecoder.decode(rawId, StandardCharsets.UTF_8);
                String ticket = URLDecoder.decode(path.substring(split + "/approvals/".length()), StandardCharsets.UTF_8);
                if (!validId(id) || ticket.isBlank()) {
                    json(exchange, 400, "error", "invalid session or approval id");
                    return;
                }
                decideApproval(exchange, id, ticket);
                return;
            }
            json(exchange, 404, "error", "not found");
        } catch (NaruSessionBusyException | NaruSessionConflictException e) {
            try {
                json(exchange, 409, "error", String.valueOf(e.getMessage()));
            } catch (IOException ignored) {
            }
        } catch (IllegalArgumentException e) {
            try {
                json(exchange, 400, "error", String.valueOf(e.getMessage()));
            } catch (IOException ignored) {
            }
        } catch (Exception e) {
            try {
                json(exchange, 500, "error", String.valueOf(e.getMessage()));
            } catch (IOException ignored) {
            }
        }
    }

    private void oauthCallback(HttpExchange exchange) throws IOException {
        Map<String, String> query = queryParams(exchange.getRequestURI().getRawQuery());
        String state = query.get("state");
        String code = query.get("code");
        String error = query.get("error");
        boolean completed = state != null && NaruOAuthCallbacks.complete(state, code, error);
        byte[] body;
        int status;
        if (completed) {
            status = 200;
            body = ("<html><body><h3>NARU OAuth</h3><p>Authorization complete. You can close this window.</p></body></html>")
                    .getBytes(StandardCharsets.UTF_8);
        } else {
            status = 400;
            body = ("<html><body><h3>NARU OAuth</h3><p>Unknown, expired, or invalid authorization request.</p></body></html>")
                    .getBytes(StandardCharsets.UTF_8);
        }
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private static Map<String, String> queryParams(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) return out;
        for (String part : raw.split("&")) {
            int eq = part.indexOf('=');
            String k = eq < 0 ? part : part.substring(0, eq);
            String v = eq < 0 ? "" : part.substring(eq + 1);
            out.put(URLDecoder.decode(k, StandardCharsets.UTF_8),
                    URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
        return out;
    }

    private boolean authorized(HttpExchange exchange) {
        String h = exchange.getRequestHeaders().getFirst("Authorization");
        if (h == null || !h.startsWith("Bearer ")) return false;
        byte[] a = token.getBytes(StandardCharsets.UTF_8);
        byte[] b = h.substring("Bearer ".length()).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(a, b);
    }

    private NElement sessionsElement() {
        Map<String, String> names = new LinkedHashMap<>();
        try {
            for (var info : workspace.sessionCatalog().list()) {
                if (info != null && info.getUuid() != null) {
                    names.put(info.getUuid(), info.getName());
                }
            }
        } catch (RuntimeException ignored) {
        }
        for (String id : knownSessions) names.putIfAbsent(id, null);
        NArrayElementBuilder arr = NElement.ofArrayBuilder();
        names.keySet().stream().sorted().forEach(id -> {
            var o = NElement.ofObjectBuilder().set("id", id);
            String name = names.get(id);
            if (name != null) o.set("name", name);
            arr.add(o.build());
        });
        return arr.build();
    }

    private void createSession(HttpExchange exchange) throws IOException {
        String raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).trim();
        String id = null;
        if (!raw.isEmpty()) {
            if (raw.startsWith("{")) {
                try {
                    NElement e = NElementReader.ofJson().read(raw);
                    id = e.asObject().get().getStringValue("id").orNull();
                } catch (RuntimeException ignored) {
                }
            } else {
                id = raw;
            }
        }
        if (id == null || id.isBlank()) id = UUID.randomUUID().toString();
        if (!validId(id)) {
            json(exchange, 400, "error", "invalid session id");
            return;
        }
        knownSessions.add(id);
        json(exchange, 200, "id", id);
    }

    private void runTurn(HttpExchange exchange, String id) throws Exception {
        String raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String text = raw;
        List<String> images = List.of();
        String requestId = null;
        String idempotencyKey = null;
        if (raw.trim().startsWith("{")) {
            try {
                NElement e = NElementReader.ofJson().read(raw);
                var obj = e.asObject().get();
                String parsed = obj.getStringValue("text").orNull();
                if (parsed != null) text = parsed;
                NElement imgEl = obj.get("images").orNull();
                images = NaruServerSupport.stringArray(imgEl);
                requestId = firstString(obj, "requestId", "request_id");
                idempotencyKey = firstString(obj, "idempotencyKey", "idempotency_key");
            } catch (RuntimeException ignored) {
            }
        }
        if ((text == null || text.isBlank()) && images.isEmpty()) {
            json(exchange, 400, "error", "turn text is required");
            return;
        }
        if (text == null) text = "";
        knownSessions.add(id);
        boolean stream = exchange.getRequestURI().getQuery() != null
                && exchange.getRequestURI().getQuery().contains("stream=true");
        String accept = exchange.getRequestHeaders().getFirst("Accept");
        if (accept != null && accept.contains("text/event-stream")) stream = true;
        if (stream) {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.getResponseHeaders().set("Cache-Control", "no-cache");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                SseInteraction interaction = new SseInteraction(out);
                NaruTurnResult result = submit(id, text, images, requestId, idempotencyKey, interaction);
                String json = NElementWriter.ofJson().formatPlain(resultElement(id, result, interaction.answer()));
                out.write(("event: result\ndata: " + json + "\n\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            return;
        }
        CaptureInteraction interaction = new CaptureInteraction();
        NaruTurnResult result = submit(id, text, images, requestId, idempotencyKey, interaction);
        if (result.failure() != null) {
            json(exchange, 500, "error", String.valueOf(result.failure()));
            return;
        }
        NElement body = resultElement(id, result, interaction.answer());
        byte[] bytes = NElementWriter.ofJson().formatPlain(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private NaruTurnResult submit(String id, String text, List<String> images,
                                  String requestId, String idempotencyKey,
                                  NaruInteraction interaction) throws Exception {
        NaruInput input = NaruInput.of(text == null ? "" : text, images);
        if (requestId != null && !requestId.isBlank()) input = input.requestId(requestId);
        if (idempotencyKey != null && !idempotencyKey.isBlank()) input = input.idempotencyKey(idempotencyKey);
        NaruTurn turn = NaruServerSupport.submit(workspace, model, id, null, input, interaction);
        Set<NaruTurn> turns = activeTurns.computeIfAbsent(id, k -> ConcurrentHashMap.newKeySet());
        turns.add(turn);
        try {
            try {
                return turn.result().get(15, TimeUnit.MINUTES);
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof Exception ex) throw ex;
                throw e;
            }
        } finally {
            turns.remove(turn);
            if (turns.isEmpty()) activeTurns.remove(id, turns);
        }
    }

    private void cancelTurns(HttpExchange exchange, String id) throws IOException {
        if (!sessionExists(id)) {
            json(exchange, 404, "error", "unknown session");
            return;
        }
        Set<NaruTurn> turns = activeTurns.get(id);
        int requested = 0;
        if (turns != null) {
            for (NaruTurn turn : new ArrayList<>(turns)) {
                if (turn.cancel()) requested++;
            }
        }
        jsonElement(exchange, 200, NElement.ofObjectBuilder()
                .set("session", id)
                .set("cancelled", requested > 0)
                .set("cancelledTurns", requested)
                .build());
    }

    private static NElement resultElement(String id, NaruTurnResult result, String answer) {
        var b = NElement.ofObjectBuilder()
                .set("session", id)
                .set("status", result == null || result.status() == null ? null : result.status().name())
                .set("answer", answer == null ? "" : answer);
        var pending = NElement.ofArrayBuilder();
        for (NaruPendingInput p : NaruServerSupport.userFacingPendingInputs(
                result == null ? null : result.pendingInputs())) {
            pending.add(NaruServerSupport.pendingInputElement(p));
        }
        b.set("pendingInputs", pending.build());
        return b.build();
    }

    private void pendingInputs(HttpExchange exchange, String id) throws IOException {
        if (!sessionExists(id)) {
            json(exchange, 404, "error", "unknown session");
            return;
        }
        NaruSession session = NaruServerSupport.openSession(workspace, model, id, null);
        var arr = NElement.ofArrayBuilder();
        for (NaruPendingInput p : NaruServerSupport.userFacingPendingInputs(session.pendingInputs())) {
            arr.add(NaruServerSupport.pendingInputElement(p));
        }
        jsonElement(exchange, 200, NElement.ofObjectBuilder()
                .set("session", id)
                .set("pendingInputs", arr.build())
                .build());
    }

    private void approvals(HttpExchange exchange, String id) throws IOException {
        if (!sessionExists(id)) {
            json(exchange, 404, "error", "unknown session");
            return;
        }
        NaruSession session = NaruServerSupport.openSession(workspace, model, id, null);
        NaruApprovalBroker broker = NaruApprovalBroker.of(session);
        var tickets = NElement.ofArrayBuilder();
        if (broker != null) {
            for (NaruApprovalTicket t : broker.tickets()) {
                if (t != null) tickets.add(t.toElement());
            }
        }
        jsonElement(exchange, 200, NElement.ofObjectBuilder()
                .set("session", id)
                .set("available", broker != null)
                .set("tickets", tickets.build())
                .build());
    }

    private void decideApproval(HttpExchange exchange, String id, String ticketId) throws IOException {
        String raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Boolean approve = null;
        boolean always = false;
        if (raw.trim().startsWith("{")) {
            try {
                NElement e = NElementReader.ofJson().read(raw);
                var obj = e.asObject().get();
                approve = obj.getBooleanValue("approve").orNull();
                if (approve == null) {
                    String decision = obj.getStringValue("decision").orNull();
                    if (decision != null) approve = "approve".equalsIgnoreCase(decision.trim())
                            || "allow".equalsIgnoreCase(decision.trim());
                }
                always = Boolean.TRUE.equals(obj.getBooleanValue("always").orNull());
            } catch (RuntimeException ignored) {
            }
        }
        if (approve == null) {
            json(exchange, 400, "error", "approve (true/false) is required");
            return;
        }
        if (!sessionExists(id)) {
            json(exchange, 404, "error", "unknown session");
            return;
        }
        NaruSession session = NaruServerSupport.openSession(workspace, model, id, null);
        NaruApprovalBroker broker = NaruApprovalBroker.of(session);
        if (broker == null) {
            json(exchange, 409, "error", "approvals extension is not installed");
            return;
        }
        NaruApprovalTicket updated = broker.decide(ticketId, approve, always);
        jsonElement(exchange, 200, NElement.ofObjectBuilder()
                .set("session", id)
                .set("ticket", updated.toElement())
                .build());
    }

    private boolean sessionExists(String id) {
        if (knownSessions.contains(id)) return true;
        try {
            for (var info : workspace.sessionCatalog().list()) {
                if (info != null && id.equals(info.getUuid())) return true;
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    private static String firstString(net.thevpc.nuts.elem.NObjectElement obj, String... keys) {
        for (String key : keys) {
            String v = obj.getStringValue(key).orNull();
            if (v != null) return v;
        }
        return null;
    }

    private static boolean validId(String id) {
        return id != null && id.matches("[A-Za-z0-9._-]{1,128}");
    }

    private static void json(HttpExchange exchange, int status, String key, Object value) throws IOException {
        jsonElement(exchange, status, NElement.ofObjectBuilder()
                .set(key, value instanceof NElement el ? el : NElement.of(value))
                .build());
    }

    private static void jsonElement(HttpExchange exchange, int status, NElement body) throws IOException {
        byte[] bytes = NElementWriter.ofJson().formatPlain(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static final class CaptureInteraction implements NaruInteraction {
        private final StringBuilder answer = new StringBuilder();
        @Override public synchronized void write(NaruLogMode mode, NMsg message) {
            if (mode == NaruLogMode.MODEL_RESPONSE) answer.append(NText.of(message).filteredText());
        }
        @Override public synchronized void writeStream(NaruLogMode mode, NMsg fragment, boolean end) {
            if (mode == NaruLogMode.MODEL_RESPONSE) answer.append(NText.of(fragment).filteredText());
        }
        synchronized String answer() { return answer.toString().trim(); }
    }

    private static final class SseInteraction implements NaruInteraction {
        private final OutputStream out;
        private final StringBuilder answer = new StringBuilder();
        private boolean wroteStream;

        SseInteraction(OutputStream out) { this.out = out; }

        private void emit(String text) {
            try {
                String quoted = NElementWriter.ofJson().formatPlain(NElement.ofString(text));
                synchronized (out) {
                    out.write(("event: chunk\ndata: " + quoted + "\n\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
            } catch (IOException ignored) {
            }
        }

        @Override public synchronized void write(NaruLogMode mode, NMsg message) {
            if (mode == NaruLogMode.MODEL_RESPONSE && !wroteStream) {
                String text = NText.of(message).filteredText();
                answer.append(text);
                emit(text);
            }
        }
        @Override public synchronized void writeStream(NaruLogMode mode, NMsg fragment, boolean end) {
            if (mode == NaruLogMode.MODEL_RESPONSE) {
                wroteStream = true;
                String text = NText.of(fragment).filteredText();
                answer.append(text);
                if (!text.isEmpty()) emit(text);
            }
        }
        synchronized String answer() { return answer.toString().trim(); }
    }
}
