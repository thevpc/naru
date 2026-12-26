package net.thevpc.naru.api.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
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
 *   <li>{@code POST /sessions/{id}/turns} with turn text (or JSON {@code {"text":"..."}});
 *       add {@code ?stream=true} or {@code Accept: text/event-stream} for SSE chunk/result events.</li>
 * </ul>
 */
public final class NaruHttpTurnServer implements AutoCloseable {

    private final NaruWorkspace workspace;
    private final String token;
    private final NaruModelConfig model;
    private final Set<String> knownSessions = ConcurrentHashMap.newKeySet();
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
        if (http != null) throw new IllegalStateException("server already started");
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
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
        return URI.create("http://127.0.0.1:" + port());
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
            if (!authorized(exchange)) {
                json(exchange, 401, "error", "unauthorized");
                return;
            }
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            if ("GET".equals(method) && "/health".equals(path)) {
                json(exchange, 200, "status", "ok");
                return;
            }
            if ("GET".equals(method) && "/sessions".equals(path)) {
                json(exchange, 200, "sessions", sessionsElement());
                return;
            }
            if ("POST".equals(method) && "/sessions".equals(path)) {
                createSession(exchange);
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
        if (raw.trim().startsWith("{")) {
            try {
                NElement e = NElementReader.ofJson().read(raw);
                String parsed = e.asObject().get().getStringValue("text").orNull();
                if (parsed != null) text = parsed;
            } catch (RuntimeException ignored) {
            }
        }
        if (text == null || text.isBlank()) {
            json(exchange, 400, "error", "turn text is required");
            return;
        }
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
                NaruTurnResult result = submit(id, text, interaction);
                String json = NElementWriter.ofJson().formatPlain(resultElement(id, result, interaction.answer()));
                out.write(("event: result\ndata: " + json + "\n\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            return;
        }
        CaptureInteraction interaction = new CaptureInteraction();
        NaruTurnResult result = submit(id, text, interaction);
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

    private NaruTurnResult submit(String id, String text, NaruInteraction interaction) throws Exception {
        NaruSessionBuilder b = workspace.newSession()
                .id(id)
                .interactive()
                .interaction(interaction)
                .hibernateAfter(Duration.ZERO)
                .maxLiveSessions(1000)
                .busy(NaruBusyPolicy.QUEUE);
        NaruTaskSpec spec = NaruTaskSpec.of().name("chat");
        if (model != null) spec.model(model.key().toString());
        b.task(spec);
        NaruSessionHandle handle = b.buildHandle();
        NaruTurn turn = handle.submit(NaruInput.of(text));
        try {
            return turn.result().get(5, TimeUnit.MINUTES);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception ex) throw ex;
            throw e;
        }
    }

    private static NElement resultElement(String id, NaruTurnResult result, String answer) {
        return NElement.ofObjectBuilder()
                .set("session", id)
                .set("status", result == null || result.status() == null ? null : result.status().name())
                .set("answer", answer == null ? "" : answer)
                .build();
    }

    private static boolean validId(String id) {
        return id != null && id.matches("[A-Za-z0-9._-]{1,128}");
    }

    private static void json(HttpExchange exchange, int status, String key, Object value) throws IOException {
        NElement body = NElement.ofObjectBuilder()
                .set(key, value instanceof NElement el ? el : NElement.of(value))
                .build();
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
