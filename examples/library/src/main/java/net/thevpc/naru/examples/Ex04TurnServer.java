package net.thevpc.naru.examples;

import net.thevpc.naru.api.agent.NaruRole;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.model.NaruModelProvider;
import net.thevpc.naru.api.model.NaruScriptedModelProvider;
import net.thevpc.naru.api.server.NaruHttpTurnServer;
import net.thevpc.naru.examples.support.Examples;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.ext.NExtensions;
import net.thevpc.nuts.io.NPath;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Example 4 — NARU embedded in a server: one turn per request, asleep in between.
 *
 * <p>{@link NaruHttpTurnServer} is the small JDK-HttpServer adapter around
 * {@code NaruSessionHandle}: durable sessions live in the workspace store, each turn
 * wakes the right session, and an optional SSE response streams chunks as they arrive.
 * The adapter requires a bearer token (explicit, system property {@code naru.server.token},
 * environment {@code NARU_SERVER_TOKEN}, or workspace {@code server.token}).
 *
 * <p>Run: {@code mvn -q exec:java -Dexample=net.thevpc.naru.examples.Ex04TurnServer}. It
 * starts the server, creates two conversations, sends turns, reads both a plain JSON result
 * and an SSE stream, and exits; add {@code -Dserve=true} and set {@code naru.server.token}
 * (or {@code NARU_SERVER_TOKEN}) to keep serving and try:
 * <pre>
 *   curl -H "Authorization: Bearer $NARU_SERVER_TOKEN" -H "Content-Type: application/json" \
 *        -d '{"text":"Hi, my name is Ada"}' localhost:8765/sessions/alice/turns
 * </pre>
 * The file store lives under the workspace folder, so a new server process pointed at the
 * same folder resumes the same conversations.
 */
public class Ex04TurnServer {

    public static void main(String[] args) throws Exception {
        NaruWorkspace ws = Examples.workspace("turn-server");
        // a nuts component instance, so it also reaches the sessions the handle rebuilds from
        // the store on each turn
        NExtensions.of().registerInstance(NaruModelProvider.class, offlineModel());

        String configured = System.getProperty("naru.server.token",
                System.getenv("NARU_SERVER_TOKEN"));
        String token = configured == null || configured.isBlank()
                ? UUID.randomUUID().toString() : configured;

        int port = Integer.getInteger("port", 8765);
        try (NaruHttpTurnServer server = new NaruHttpTurnServer(ws, token, Examples.model()).start(port)) {
            System.out.println("listening on http://localhost:" + server.port()
                    + "  (Authorization: Bearer <token>)");
            HttpClient client = HttpClient.newHttpClient();

            requireStatus(send(client, "GET", server.uri() + "/health", token, null), 200);
            requireStatus(send(client, "GET", server.uri() + "/health", "wrong-token", null), 401);

            for (String[] call : List.of(
                    new String[]{"alice", "/sessions"},
                    new String[]{"bob", "/sessions"})) {
                HttpRequest req = HttpRequest.newBuilder(URI.create(server.uri() + call[1]))
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"id\":\"" + call[0] + "\"}"))
                        .build();
                requireStatus(client.send(req, HttpResponse.BodyHandlers.ofString()), 200);
            }

            // Two users, interleaved. Every request finds its conversation asleep in the store.
            for (String[] call : List.of(
                    new String[]{"alice", "Hi, my name is Ada."},
                    new String[]{"bob", "Hi, my name is Linus."},
                    new String[]{"alice", "What is my name?"},
                    new String[]{"bob", "What is my name?"})) {
                String body = send(client, "POST", server.uri() + "/sessions/" + call[0] + "/turns",
                        token, call[1]).body();
                String answer = answerOf(body);
                System.out.println(call[0] + " > " + call[1]);
                System.out.println(call[0] + " < " + answer);
            }

            // The same turn with Accept: text/event-stream yields chunk events plus a result event.
            HttpResponse<String> streamed = send(client, "POST",
                    server.uri() + "/sessions/alice/turns?stream=true", token, "What is my name?");
            requireStatus(streamed, 200);
            System.out.println("alice (sse) < " + streamed.body().replace("\n", " | "));

            HttpResponse<String> listed = send(client, "GET", server.uri() + "/sessions", token, null);
            System.out.println("sessions: " + listed.body());

            NPath sessions = ws.projectDirectory().resolve(".naru/local/sessions");
            System.out.println("conversations at rest in the store: "
                    + sessions.list().stream().map(NPath::name).toList());

            if (Boolean.getBoolean("serve")) {
                System.out.println("server kept open (Ctrl-C to stop)");
                Thread.sleep(Long.MAX_VALUE);
            }
        }
        System.exit(0);
    }

    private static HttpResponse<String> send(HttpClient client, String method, String url,
                                             String token, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void requireStatus(HttpResponse<String> response, int expected) {
        if (response.statusCode() != expected) {
            throw new IllegalStateException("expected HTTP " + expected + " but got "
                    + response.statusCode() + ": " + response.body());
        }
    }

    private static String answerOf(String json) {
        NElement e = NElementReader.ofJson().read(json);
        return e.asObject().get().getStringValue("answer").orNull();
    }

    /** Offline stand-ins. The second answer only works if the first turn survived hibernation. */
    private static NaruScriptedModelProvider offlineModel() {
        Pattern intro = Pattern.compile("my name is (\\w+)", Pattern.CASE_INSENSITIVE);
        return new NaruScriptedModelProvider()
                .when("what is my name", r -> {
                    for (NaruMessage m : r.messages()) {
                        if (m.getRole() == NaruRole.user && m.getFilteredContent() != null) {
                            Matcher matcher = intro.matcher(m.getFilteredContent());
                            if (matcher.find()) {
                                return NaruMessage.assistant("Your name is " + matcher.group(1) + ".");
                            }
                        }
                    }
                    return NaruMessage.assistant("I don't know your name yet.");
                })
                .when("my name is", r -> {
                    Matcher matcher = intro.matcher(r.messages().get(r.messages().size() - 1).getFilteredContent());
                    return NaruMessage.assistant(matcher.find() ? "Nice to meet you, " + matcher.group(1) + "!" : "Hello!");
                });
    }
}
