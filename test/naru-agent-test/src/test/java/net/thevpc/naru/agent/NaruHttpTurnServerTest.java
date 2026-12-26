package net.thevpc.naru.agent;

import net.thevpc.naru.api.agent.NaruRole;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelKey;
import net.thevpc.naru.api.model.NaruModelProvider;
import net.thevpc.naru.api.model.NaruScriptedModelProvider;
import net.thevpc.naru.api.server.NaruHttpTurnServer;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.ext.NExtensions;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class NaruHttpTurnServerTest {

    @BeforeAll
    static void boot() {
        Nuts.require();
    }

    private static NaruModelConfig scriptedModel() {
        return new NaruModelConfig(NaruModelKey.of(
                NaruScriptedModelProvider.DEFAULT_NAME + "/" + NaruScriptedModelProvider.DEFAULT_MODEL));
    }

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
                    Matcher matcher = intro.matcher(
                            r.messages().get(r.messages().size() - 1).getFilteredContent());
                    return NaruMessage.assistant(matcher.find()
                            ? "Nice to meet you, " + matcher.group(1) + "!" : "Hello!");
                });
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

    private static String jsonString(String json, String key) {
        NElement e = NElementReader.ofJson().read(json);
        return e.asObject().get().getStringValue(key).orNull();
    }

    @Test
    public void authenticatedTurnStreamsAndSurvivesRestart() throws Exception {
        NPath dir = NPath.ofTempFolder("naru-http-server-" + System.nanoTime()).mkdirs();
        String token = "test-bearer-token";
        HttpClient client = HttpClient.newHttpClient();
        String id = "conv-http";
        String uri;

        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(dir);
        NExtensions.of().registerInstance(NaruModelProvider.class, offlineModel());
        try (NaruHttpTurnServer server = new NaruHttpTurnServer(ws, token, scriptedModel()).start(0)) {
            uri = server.uri().toString();
            assertEquals(401, send(client, "GET", uri + "/health", "wrong", null).statusCode());

            HttpResponse<String> health = send(client, "GET", uri + "/health", token, null);
            assertEquals(200, health.statusCode());
            assertEquals("ok", jsonString(health.body(), "status"));

            HttpResponse<String> created = send(client, "POST", uri + "/sessions", token,
                    "{\"id\":\"" + id + "\"}");
            assertEquals(200, created.statusCode());
            assertEquals(id, jsonString(created.body(), "id"));

            HttpResponse<String> invalid = send(client, "POST", uri + "/sessions", token,
                    "{\"id\":\"../escape\"}");
            assertEquals(400, invalid.statusCode());

            HttpResponse<String> first = send(client, "POST", uri + "/sessions/" + id + "/turns",
                    token, "Hi, my name is Ada.");
            assertEquals(200, first.statusCode(), first.body());
            assertEquals("Nice to meet you, Ada!", jsonString(first.body(), "answer"));
            assertEquals("HIBERNATED", jsonString(first.body(), "status"));

            HttpResponse<String> stream = send(client, "POST",
                    uri + "/sessions/" + id + "/turns?stream=true", token, "What is my name?");
            assertEquals(200, stream.statusCode(), stream.body());
            assertTrue(stream.headers().firstValue("Content-Type").orElse("").contains("text/event-stream"));
            assertTrue(stream.body().contains("event: chunk"), stream.body());
            assertTrue(stream.body().contains("event: result"), stream.body());
            assertTrue(stream.body().contains("Your name is Ada."), stream.body());
        }

        // A fresh workspace/server pointed at the same project folder reloads the durable session.
        NaruWorkspace restartedWs = NaruWorkspace.of().projectDirectory(dir);
        NExtensions.of().registerInstance(NaruModelProvider.class, offlineModel());
        try (NaruHttpTurnServer restarted = new NaruHttpTurnServer(restartedWs, token, scriptedModel()).start(0)) {
            String base = restarted.uri().toString();
            HttpResponse<String> listed = send(client, "GET", base + "/sessions", token, null);
            assertEquals(200, listed.statusCode());
            assertTrue(listed.body().contains(id), listed.body());

            HttpResponse<String> afterRestart = send(client, "POST", base + "/sessions/" + id + "/turns",
                    token, "What is my name?");
            assertEquals(200, afterRestart.statusCode(), afterRestart.body());
            assertEquals("Your name is Ada.", jsonString(afterRestart.body(), "answer"));
        }
    }
}
