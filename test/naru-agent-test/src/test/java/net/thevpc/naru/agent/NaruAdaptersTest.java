package net.thevpc.naru.agent;

import net.thevpc.naru.api.access.NaruAccessEffect;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruPermissionRule;
import net.thevpc.naru.api.access.NaruPermissionStore;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruSessionHistory;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelKey;
import net.thevpc.naru.api.model.NaruModelProvider;
import net.thevpc.naru.api.model.NaruScriptedModelProvider;
import net.thevpc.naru.api.server.NaruAcpAdapter;
import net.thevpc.naru.api.server.NaruHttpTurnServer;
import net.thevpc.naru.api.server.NaruIdeAdapter;
import net.thevpc.naru.api.server.NaruWebAdapter;
import net.thevpc.naru.api.server.NaruOAuthCallbacks;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.ext.NExtensions;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class NaruAdaptersTest {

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
                .when("my name is", r -> {
                    Matcher matcher = intro.matcher(
                            r.messages().get(r.messages().size() - 1).getFilteredContent());
                    return NaruMessageAssistant.answer(matcher.find()
                            ? "Nice to meet you, " + matcher.group(1) + "!" : "Hello!");
                });
    }

    /** Tiny helper so the test does not depend on desktop roles. */
    private static final class NaruMessageAssistant {
        static net.thevpc.naru.api.model.NaruMessage answer(String text) {
            return net.thevpc.naru.api.model.NaruMessage.assistant(text);
        }
    }

    private static String jsonId(NObjectElement o) {
        NElement id = o.get("id").orNull();
        if (id == null || id.isNull()) return null;
        String s = id.asStringValue().orNull();
        return s == null ? String.valueOf(id) : s;
    }

    @Test
    void webAdapterServesChatPageAndCorsWithoutAuthentication() throws Exception {
        Path dir = Files.createTempDirectory("naru-web-adapter-");
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        try (NaruHttpTurnServer server = new NaruHttpTurnServer(ws, "token", scriptedModel()).start(0)) {
            HttpClient client = HttpClient.newHttpClient();
            HttpRequest page = HttpRequest.newBuilder(URI.create(server.uri() + "/")).GET().build();
            HttpResponse<String> response = client.send(page, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            assertTrue(response.headers().firstValue("Content-Type").orElse("").contains("text/html"));
            assertTrue(response.headers().firstValue("Access-Control-Allow-Origin").orElse("").equals("*"));
            assertTrue(response.body().contains("id=\"prompt\""), response.body());
            assertTrue(response.body().contains("/sessions/"), response.body());
            assertTrue(response.body().contains("stream=true"), "web client uses SSE streaming");
            assertTrue(response.body().contains("id=\"files\""), "web client accepts image attachments");
            assertTrue(response.body().contains("id=\"textFiles\""), "web client accepts text file attachments");
            assertTrue(response.body().contains("renderMarkdown"), "web client renders markdown");
            assertTrue(response.body().contains("id=\"pending\""), "web client renders pending input questions");
            assertTrue(response.body().contains("id=\"cancel\""), "web client exposes turn cancellation");
            assertTrue(response.body().contains("/cancel"), "web client calls the cancel endpoint");
            assertTrue(response.body().contains("/history"), "web client loads saved history");
            assertTrue(response.body().contains("id=\"renameSession\""), "web client can rename a session");
            assertTrue(response.body().contains("id=\"model\""), "web client can select a model");
            assertTrue(response.body().contains("/models"), "web client loads the model catalog");
            assertTrue(response.body().contains("id=\"deleteSession\""), "web client can delete a saved session");
            assertTrue(NaruWebAdapter.serves("GET", "/web"), "web route serves the page");
            assertFalse(NaruWebAdapter.serves("POST", "/web"), "only GET is served");

            HttpRequest options = HttpRequest.newBuilder(URI.create(server.uri() + "/sessions"))
                    .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build();
            HttpResponse<String> preflight = client.send(options, HttpResponse.BodyHandlers.ofString());
            assertEquals(204, preflight.statusCode());
        }
    }

    @Test
    void httpOauthCallbackCompletesPendingAuthorizationWithoutBearer() throws Exception {
        Path dir = Files.createTempDirectory("naru-oauth-http-");
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        java.util.concurrent.CompletableFuture<NaruOAuthCallbacks.Result> fut =
                NaruOAuthCallbacks.register("state-http", "http://auth.example.test/authorize");
        try (NaruHttpTurnServer server = new NaruHttpTurnServer(ws, "token", scriptedModel()).start(0)) {
            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> callback = client.send(HttpRequest.newBuilder(
                            URI.create(server.uri() + "/oauth/callback?state=state-http&code=code-http"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, callback.statusCode(), callback.body());
            NaruOAuthCallbacks.Result r = fut.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("code-http", r.code());
            assertEquals(null, r.error());

            HttpResponse<String> pending = client.send(HttpRequest.newBuilder(
                            URI.create(server.uri() + "/oauth/pending"))
                    .header("Authorization", "Bearer token").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, pending.statusCode(), pending.body());
            assertTrue(pending.body().contains("pending"), pending.body());
        }
    }

    private static NaruModelConfig blockingModel(String providerName, CountDownLatch entered, CountDownLatch release) {
        NaruScriptedModelProvider provider = new NaruScriptedModelProvider(providerName)
                .when("wait for cancel", r -> {
                    entered.countDown();
                    try {
                        release.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return NaruMessageAssistant.answer("late answer");
                });
        NExtensions.of().registerInstance(NaruModelProvider.class, provider);
        return new NaruModelConfig(NaruModelKey.of(providerName + "/" + NaruScriptedModelProvider.DEFAULT_MODEL));
    }

    private static NaruModelConfig rememberingModel(String providerName) {
        NaruScriptedModelProvider provider = new NaruScriptedModelProvider(providerName)
                .when("remember alpha", r -> NaruMessageAssistant.answer("alpha remembered"));
        NExtensions.of().registerInstance(NaruModelProvider.class, provider);
        return new NaruModelConfig(NaruModelKey.of(providerName + "/" + NaruScriptedModelProvider.DEFAULT_MODEL));
    }

    private static String scriptedAnsweringProvider(String providerName, String reply) {
        NaruScriptedModelProvider provider = new NaruScriptedModelProvider(providerName)
                .when("which model", r -> NaruMessageAssistant.answer(reply));
        NExtensions.of().registerInstance(NaruModelProvider.class, provider);
        return providerName;
    }

    @Test
    void httpModelsListsAndPerTurnModelOverrideSwitchesModel() throws Exception {
        String providerA = scriptedAnsweringProvider("model-a-" + System.nanoTime(), "answer from A");
        String providerB = scriptedAnsweringProvider("model-b-" + System.nanoTime(), "answer from B");
        NaruModelConfig modelA = new NaruModelConfig(
                NaruModelKey.of(providerA + "/" + NaruScriptedModelProvider.DEFAULT_MODEL));
        String modelBKey = providerB + "/" + NaruScriptedModelProvider.DEFAULT_MODEL;
        Path dir = Files.createTempDirectory("naru-http-models-");
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        try (NaruHttpTurnServer server = new NaruHttpTurnServer(ws, "token", modelA).start(0)) {
            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> models = client.send(HttpRequest.newBuilder(
                            URI.create(server.uri() + "/models"))
                    .header("Authorization", "Bearer token").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, models.statusCode(), models.body());
            NObjectElement modelsBody = NElementReader.ofJson().read(models.body()).asObject().get();
            assertEquals(modelA.key().toString(), modelsBody.getStringValue("default").orNull());
            assertTrue(models.body().contains(providerA + "/default"), models.body());
            assertTrue(models.body().contains(providerB + "/default"), models.body());

            assertEquals(200, client.send(HttpRequest.newBuilder(URI.create(server.uri() + "/sessions"))
                    .header("Authorization", "Bearer token").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"id\":\"model-sel\"}"))
                    .build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            HttpResponse<String> first = client.send(HttpRequest.newBuilder(
                            URI.create(server.uri() + "/sessions/model-sel/turns"))
                    .header("Authorization", "Bearer token").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"text\":\"which model\"}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, first.statusCode(), first.body());
            assertTrue(first.body().contains("answer from A"), first.body());

            String overrideBody = "{\"text\":\"which model\",\"model\":\"" + modelBKey + "\"}";
            HttpResponse<String> second = client.send(HttpRequest.newBuilder(
                            URI.create(server.uri() + "/sessions/model-sel/turns"))
                    .header("Authorization", "Bearer token").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(overrideBody))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, second.statusCode(), second.body());
            assertTrue(second.body().contains("answer from B"), second.body());

            HttpResponse<String> third = client.send(HttpRequest.newBuilder(
                            URI.create(server.uri() + "/sessions/model-sel/turns"))
                    .header("Authorization", "Bearer token").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"text\":\"which model\"}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, third.statusCode(), third.body());
            assertTrue(third.body().contains("answer from B"), "model override persists on the task: " + third.body());
        }
    }

    @Test
    void httpHistoryAndDeleteExposeSavedConversation() throws Exception {
        Path dir = Files.createTempDirectory("naru-http-history-");
        NaruModelConfig model = rememberingModel("history-" + System.nanoTime());
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        try (NaruHttpTurnServer server = new NaruHttpTurnServer(ws, "token", model).start(0)) {
            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> created = client.send(HttpRequest.newBuilder(
                            URI.create(server.uri() + "/sessions"))
                    .header("Authorization", "Bearer token")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"id\":\"hist-1\"}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, created.statusCode(), created.body());
            HttpResponse<String> turn = client.send(HttpRequest.newBuilder(
                            URI.create(server.uri() + "/sessions/hist-1/turns"))
                    .header("Authorization", "Bearer token")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"text\":\"remember alpha\"}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, turn.statusCode(), turn.body());
            assertTrue(turn.body().contains("alpha remembered"), turn.body());

            NaruWorkspace fresh = NaruWorkspace.of().projectDirectory(NPath.of(dir));
            List<NaruSessionHistory.TaskMessages> persisted = NaruSessionHistory.read(fresh, "hist-1");
            assertFalse(persisted.isEmpty(), "fresh workspace reads saved history");
            assertTrue(persisted.stream()
                            .flatMap(t -> t.messages().stream())
                            .anyMatch(m -> String.valueOf(m.getFilteredContent()).contains("remember alpha")),
                    "persisted history keeps the user turn");

            HttpResponse<String> history = client.send(HttpRequest.newBuilder(
                            URI.create(server.uri() + "/sessions/hist-1/history"))
                    .header("Authorization", "Bearer token").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, history.statusCode(), history.body());
            NObjectElement historyBody = NElementReader.ofJson().read(history.body()).asObject().get();
            assertTrue(historyBody.get("items").get().asArray().get().children().size() >= 2, history.body());
            assertTrue(history.body().contains("remember alpha"), history.body());
            assertTrue(history.body().contains("alpha remembered"), history.body());

            HttpResponse<String> renamed = client.send(HttpRequest.newBuilder(
                            URI.create(server.uri() + "/sessions/hist-1/rename"))
                    .header("Authorization", "Bearer token")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"Renamed History\"}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, renamed.statusCode(), renamed.body());
            assertEquals("Renamed History", NElementReader.ofJson().read(renamed.body()).asObject().get()
                    .getStringValue("name").get());
            HttpResponse<String> listing = client.send(HttpRequest.newBuilder(
                            URI.create(server.uri() + "/sessions"))
                    .header("Authorization", "Bearer token").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, listing.statusCode(), listing.body());
            assertTrue(listing.body().contains("Renamed History"), listing.body());

            HttpResponse<String> deleted = client.send(HttpRequest.newBuilder(
                            URI.create(server.uri() + "/sessions/hist-1"))
                    .header("Authorization", "Bearer token").DELETE().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, deleted.statusCode(), deleted.body());
            assertEquals(true, NElementReader.ofJson().read(deleted.body()).asObject().get()
                    .getBooleanValue("deleted").orNull(), deleted.body());
            HttpResponse<String> gone = client.send(HttpRequest.newBuilder(
                            URI.create(server.uri() + "/sessions/hist-1/history"))
                    .header("Authorization", "Bearer token").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(404, gone.statusCode(), gone.body());
        }
    }

    @Test
    void httpCancelEndpointInterruptsActiveTurnWithoutWaitingForModel() throws Exception {
        Path dir = Files.createTempDirectory("naru-http-cancel-");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        NaruModelConfig model = blockingModel("http-cancel-" + System.nanoTime(), entered, release);
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        try (NaruHttpTurnServer server = new NaruHttpTurnServer(ws, "token", model).start(0)) {
            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> created = client.send(HttpRequest.newBuilder(
                            URI.create(server.uri() + "/sessions"))
                    .header("Authorization", "Bearer token")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"id\":\"cancel-http\"}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, created.statusCode(), created.body());
            CompletableFuture<HttpResponse<String>> pending = client.sendAsync(HttpRequest.newBuilder(
                            URI.create(server.uri() + "/sessions/cancel-http/turns"))
                    .header("Authorization", "Bearer token")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"text\":\"wait for cancel\"}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertTrue(entered.await(30, TimeUnit.SECONDS), "turn reached the model");
            HttpResponse<String> cancelled = client.send(HttpRequest.newBuilder(
                            URI.create(server.uri() + "/sessions/cancel-http/cancel"))
                    .header("Authorization", "Bearer token")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, cancelled.statusCode(), cancelled.body());
            NObjectElement cancelBody = NElementReader.ofJson().read(cancelled.body()).asObject().get();
            assertEquals(true, cancelBody.getBooleanValue("cancelled").orNull(), cancelled.body());
            HttpResponse<String> turn = pending.get(30, TimeUnit.SECONDS);
            assertEquals(200, turn.statusCode(), turn.body());
            NObjectElement turnBody = NElementReader.ofJson().read(turn.body()).asObject().get();
            assertEquals("INTERRUPTED", turnBody.getStringValue("status").orNull(), turn.body());
        } finally {
            release.countDown();
        }
    }

    @Test
    void acpSessionLoadReplaysPersistedHistory() throws Exception {
        Path dir = Files.createTempDirectory("naru-acp-load-");
        NaruModelConfig model = rememberingModel("acp-load-" + System.nanoTime());
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        String savedSessionId;
        PipedInputStream in = new PipedInputStream();
        PipedOutputStream toAdapter = new PipedOutputStream(in);
        PipedInputStream fromAdapter = new PipedInputStream();
        PipedOutputStream adapterOut = new PipedOutputStream(fromAdapter);
        Thread first = new Thread(() -> {
            Nuts.require();
            try {
                new NaruAcpAdapter(ws, model, in, adapterOut).run();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, "acp-load-first");
        first.start();
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(toAdapter, StandardCharsets.UTF_8));
        BufferedReader reader = new BufferedReader(new InputStreamReader(fromAdapter, StandardCharsets.UTF_8));
        try {
            writer.write("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":1}}\n");
            writer.flush();
            assertNotNull(readUntilId(reader, "1", new ArrayList<>()));
            writer.write("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"session/new\",\"params\":{\"cwd\":\""
                    + dir.toString().replace("\\", "\\\\") + "\"}}\n");
            writer.flush();
            NObjectElement created = readUntilId(reader, "2", new ArrayList<>());
            savedSessionId = created.getObject("result").get().getStringValue("sessionId").get();
            writer.write("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"session/prompt\",\"params\":{\"sessionId\":\""
                    + savedSessionId + "\",\"prompt\":[{\"type\":\"text\",\"text\":\"remember alpha\"}]}}\n");
            writer.flush();
            NObjectElement done = readUntilId(reader, "3", new ArrayList<>());
            assertNotNull(done);
            assertTrue(done.toString().contains("alpha remembered") || done.toString().contains("end_turn"), done.toString());
        } finally {
            writer.close();
            reader.close();
            first.join(5000);
        }

        NaruWorkspace ws2 = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        PipedInputStream in2 = new PipedInputStream();
        PipedOutputStream toAdapter2 = new PipedOutputStream(in2);
        PipedInputStream fromAdapter2 = new PipedInputStream();
        PipedOutputStream adapterOut2 = new PipedOutputStream(fromAdapter2);
        Thread second = new Thread(() -> {
            Nuts.require();
            try {
                new NaruAcpAdapter(ws2, model, in2, adapterOut2).run();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, "acp-load-second");
        second.start();
        BufferedWriter writer2 = new BufferedWriter(new OutputStreamWriter(toAdapter2, StandardCharsets.UTF_8));
        BufferedReader reader2 = new BufferedReader(new InputStreamReader(fromAdapter2, StandardCharsets.UTF_8));
        try {
            writer2.write("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":1}}\n");
            writer2.flush();
            NObjectElement init = readUntilId(reader2, "1", new ArrayList<>());
            assertEquals(true, init.getObject("result").get().getObject("agentCapabilities").get()
                    .getBooleanValue("loadSession").get());
            writer2.write("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"session/load\",\"params\":{\"sessionId\":\""
                    + savedSessionId + "\",\"cwd\":\"" + dir.toString().replace("\\", "\\\\") + "\"}}\n");
            writer2.flush();
            List<NObjectElement> replayed = new ArrayList<>();
            NObjectElement loaded = readUntilId(reader2, "2", replayed);
            assertNotNull(loaded, "session/load response");
            assertEquals(savedSessionId, loaded.getObject("result").get().getStringValue("sessionId").get());
            String replayText = replayed.toString();
            assertTrue(replayText.contains("remember alpha"), replayText);
            assertTrue(replayText.contains("alpha remembered"), replayText);
            assertTrue(replayText.contains("user_message_chunk"), replayText);
            assertTrue(replayText.contains("agent_message_chunk"), replayText);
        } finally {
            writer2.close();
            reader2.close();
            second.join(5000);
        }
    }

    @Test
    void acpApprovalsAndPendingInputQueriesWork() throws Exception {
        Path dir = Files.createTempDirectory("naru-acp-approvals-");
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        NaruSession seed = ws.newSession()
                .sessionDir(NPath.of(dir))
                .interaction(new NaruStreamInteraction(o -> { }))
                .build();
        NaruPermissionStore permissionStore = NaruPermissionStore.of(seed);
        assertNotNull(permissionStore);
        assertEquals(null, permissionStore.writeProjectRules(List.of(new NaruPermissionRule()
                .id("acp-ask-write").resourceType(NaruResourceType.TOOL).patterns("file_write")
                .actions(NaruAction.CALL).effect(NaruAccessEffect.ASK)), NaruAccessEffect.ALLOW));

        String providerName = "acp-approval-" + System.nanoTime();
        NaruScriptedModelProvider provider = new NaruScriptedModelProvider(providerName)
                .callTool("write approved", "file_write",
                        Map.of("path", NElement.of("acp-approved.txt"),
                                "content", NElement.of("ok\n")),
                        result -> "done: " + result)
                .callTool("ask ide", "ask_user",
                        Map.of("question", NElement.of("What now?")),
                        result -> "answer: " + result);
        NExtensions.of().registerInstance(NaruModelProvider.class, provider);
        NaruModelConfig model = new NaruModelConfig(
                NaruModelKey.of(providerName + "/" + NaruScriptedModelProvider.DEFAULT_MODEL));

        java.nio.channels.Pipe toServerPipe = java.nio.channels.Pipe.open();
        java.io.InputStream in = java.nio.channels.Channels.newInputStream(toServerPipe.source());
        java.io.OutputStream toAdapter = java.nio.channels.Channels.newOutputStream(toServerPipe.sink());
        java.nio.channels.Pipe fromServerPipe = java.nio.channels.Pipe.open();
        java.io.OutputStream adapterOut = java.nio.channels.Channels.newOutputStream(fromServerPipe.sink());
        java.io.InputStream fromAdapter = java.nio.channels.Channels.newInputStream(fromServerPipe.source());
        Thread server = new Thread(() -> {
            Nuts.require();
            try {
                new NaruAcpAdapter(ws, model, in, adapterOut).run();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, "acp-approval-test");
        server.start();
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(toAdapter, StandardCharsets.UTF_8));
        BufferedReader reader = new BufferedReader(new InputStreamReader(fromAdapter, StandardCharsets.UTF_8));
        try {
            writer.write("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":1}}\n");
            writer.flush();
            assertNotNull(readUntilId(reader, "1", new ArrayList<>()));
            writer.write("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"session/new\",\"params\":{\"cwd\":\""
                    + dir.toString().replace("\\", "\\\\") + "\"}}\n");
            writer.flush();
            NObjectElement created = readUntilId(reader, "2", new ArrayList<>());
            String sessionId = created.getObject("result").get().getStringValue("sessionId").get();
            writer.write("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"session/prompt\",\"params\":{\"sessionId\":\""
                    + sessionId + "\",\"prompt\":[{\"type\":\"text\",\"text\":\"write approved\"}]}}\n");
            writer.flush();
            List<NObjectElement> seen = new ArrayList<>();
            assertNotNull(readUntilId(reader, "3", seen));
            assertTrue(seen.toString().contains("APPROVAL REQUIRED"), seen.toString());
            assertFalse(Files.exists(dir.resolve("acp-approved.txt")));

            writer.write("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"session/approvals\",\"params\":{\"sessionId\":\""
                    + sessionId + "\"}}\n");
            writer.flush();
            NObjectElement listing = readUntilId(reader, "4", new ArrayList<>());
            assertNotNull(listing);
            NElement tickets = listing.getObject("result").get().get("tickets").orNull();
            assertNotNull(tickets);
            assertFalse(tickets.asArray().get().children().isEmpty(), listing.toString());
            String ticketId = tickets.asArray().get().children().get(0).asObject().get().getStringValue("id").get();

            writer.write("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"session/approval/decide\",\"params\":{\"sessionId\":\""
                    + sessionId + "\",\"ticket\":\"" + ticketId + "\",\"approve\":true,\"always\":false}}\n");
            writer.flush();
            NObjectElement decided = readUntilId(reader, "5", new ArrayList<>());
            assertNotNull(decided);
            assertEquals("APPROVED_ONCE", decided.getObject("result").get().getObject("ticket").get()
                    .getStringValue("status").get());

            writer.write("{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"session/prompt\",\"params\":{\"sessionId\":\""
                    + sessionId + "\",\"prompt\":[{\"type\":\"text\",\"text\":\"write approved\"}]}}\n");
            writer.flush();
            assertNotNull(readUntilId(reader, "6", new ArrayList<>()));
            assertTrue(Files.exists(dir.resolve("acp-approved.txt")));

            writer.write("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"session/new\",\"params\":{\"cwd\":\""
                    + dir.toString().replace("\\", "\\\\") + "\"}}\n");
            writer.flush();
            String inputSession = readUntilId(reader, "7", new ArrayList<>())
                    .getObject("result").get().getStringValue("sessionId").get();
            writer.write("{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"session/prompt\",\"params\":{\"sessionId\":\""
                    + inputSession + "\",\"prompt\":[{\"type\":\"text\",\"text\":\"ask ide\"}]}}\n");
            writer.flush();
            assertNotNull(readUntilId(reader, "8", new ArrayList<>()));
            writer.write("{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"session/inputs\",\"params\":{\"sessionId\":\""
                    + inputSession + "\"}}\n");
            writer.flush();
            NObjectElement inputs = readUntilId(reader, "9", new ArrayList<>());
            assertNotNull(inputs);
            assertTrue(inputs.toString().contains("What now?"), inputs.toString());
            writer.write("{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"session/prompt\",\"params\":{\"sessionId\":\""
                    + inputSession + "\",\"prompt\":[{\"type\":\"text\",\"text\":\"Ada\"}]}}\n");
            writer.flush();
            List<NObjectElement> answerUpdates = new ArrayList<>();
            assertNotNull(readUntilId(reader, "10", answerUpdates));
            assertTrue(answerUpdates.toString().contains("answer: Ada"), answerUpdates.toString());
        } finally {
            writer.close();
            reader.close();
            server.join(5000);
        }
    }

    @Test
    void acpCancelNotificationCancelsRunningPrompt() throws Exception {
        Path dir = Files.createTempDirectory("naru-acp-cancel-");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        NaruModelConfig model = blockingModel("acp-cancel-" + System.nanoTime(), entered, release);
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        PipedInputStream in = new PipedInputStream();
        PipedOutputStream toAdapter = new PipedOutputStream(in);
        PipedInputStream fromAdapter = new PipedInputStream();
        PipedOutputStream adapterOut = new PipedOutputStream(fromAdapter);
        Thread server = new Thread(() -> {
            Nuts.require();
            try {
                new NaruAcpAdapter(ws, model, in, adapterOut).run();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, "acp-cancel-test");
        server.start();
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(toAdapter, StandardCharsets.UTF_8));
        BufferedReader reader = new BufferedReader(new InputStreamReader(fromAdapter, StandardCharsets.UTF_8));
        try {
            writer.write("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":1}}\n");
            writer.flush();
            assertNotNull(readUntilId(reader, "1", new ArrayList<>()));
            writer.write("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"session/new\",\"params\":{\"cwd\":\""
                    + dir.toString().replace("\\", "\\\\") + "\"}}\n");
            writer.flush();
            NObjectElement created = readUntilId(reader, "2", new ArrayList<>());
            assertNotNull(created);
            String sessionId = created.getObject("result").get().getStringValue("sessionId").get();
            writer.write("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"session/prompt\",\"params\":{\"sessionId\":\""
                    + sessionId + "\",\"prompt\":[{\"type\":\"text\",\"text\":\"wait for cancel\"}]}}\n");
            writer.flush();
            assertTrue(entered.await(30, TimeUnit.SECONDS), "ACP prompt reached the model");
            writer.write("{\"jsonrpc\":\"2.0\",\"method\":\"session/cancel\",\"params\":{\"sessionId\":\""
                    + sessionId + "\"}}\n");
            writer.flush();
            NObjectElement done = readUntilId(reader, "3", new ArrayList<>());
            assertNotNull(done);
            assertEquals("cancelled", done.getObject("result").get().getStringValue("stopReason").get());
        } finally {
            release.countDown();
            writer.close();
            reader.close();
            server.join(5000);
        }
    }

    @Test
    void acpAdapterHandlesInitializeSessionPromptAndStreamingUpdates() throws Exception {
        Path dir = Files.createTempDirectory("naru-acp-");
        NExtensions.of().registerInstance(NaruModelProvider.class, offlineModel());
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        PipedInputStream in = new PipedInputStream();
        PipedOutputStream toAdapter = new PipedOutputStream(in);
        PipedInputStream fromAdapter = new PipedInputStream();
        PipedOutputStream adapterOut = new PipedOutputStream(fromAdapter);
        Thread server = new Thread(() -> {
            Nuts.require();
            try {
                new NaruAcpAdapter(ws, scriptedModel(), in, adapterOut).run();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, "acp-test");
        server.start();
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(toAdapter, StandardCharsets.UTF_8));
        BufferedReader reader = new BufferedReader(new InputStreamReader(fromAdapter, StandardCharsets.UTF_8));
        try {
            writer.write("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":1}}\n");
            writer.flush();
            NObjectElement init = readUntilId(reader, "1", new ArrayList<>());
            assertNotNull(init);
            assertEquals("naru", init.getObject("result").get().getObject("agentInfo").get().getStringValue("name").get());

            writer.write("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"session/new\",\"params\":{\"cwd\":\""
                    + dir.toString().replace("\\", "\\\\") + "\"}}\n");
            writer.flush();
            NObjectElement created = readUntilId(reader, "2", new ArrayList<>());
            assertNotNull(created);
            String sessionId = created.getObject("result").get().getStringValue("sessionId").get();
            assertTrue(sessionId.startsWith("acp-"), sessionId);

            writer.write("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"session/prompt\",\"params\":{\"sessionId\":\""
                    + sessionId + "\",\"prompt\":[{\"type\":\"text\",\"text\":\"Hi, my name is Ada.\"}]}}\n");
            writer.flush();
            List<NObjectElement> seen = new ArrayList<>();
            NObjectElement done = readUntilId(reader, "3", seen);
            assertNotNull(done, "prompt response must arrive");
            assertEquals("end_turn", done.getObject("result").get().getStringValue("stopReason").get());
            boolean sawChunk = false;
            for (NObjectElement n : seen) {
                if ("session/update".equals(n.getStringValue("method").orNull())) {
                    String text = n.toString();
                    if (text.contains("Nice to meet you, Ada!")) sawChunk = true;
                }
            }
            assertTrue(sawChunk, "agent_message_chunk notification carries the answer: " + seen);
        } finally {
            writer.close();
            reader.close();
            server.join(5000);
        }
    }

    @Test
    void ideCancelNotificationCancelsRunningChat() throws Exception {
        Path dir = Files.createTempDirectory("naru-ide-cancel-");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        NaruModelConfig model = blockingModel("ide-cancel-" + System.nanoTime(), entered, release);
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        PipedInputStream in = new PipedInputStream();
        PipedOutputStream toAdapter = new PipedOutputStream(in);
        PipedInputStream fromAdapter = new PipedInputStream();
        PipedOutputStream adapterOut = new PipedOutputStream(fromAdapter);
        Thread server = new Thread(() -> {
            Nuts.require();
            try {
                new NaruIdeAdapter(ws, model, in, adapterOut).run();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, "ide-cancel-test");
        server.start();
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(toAdapter, StandardCharsets.UTF_8));
        BufferedReader reader = new BufferedReader(new InputStreamReader(fromAdapter, StandardCharsets.UTF_8));
        try {
            writer.write("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}\n");
            writer.flush();
            NObjectElement init = readUntilId(reader, "1", new ArrayList<>());
            assertNotNull(init);
            assertEquals(true, init.getObject("result").get().getObject("capabilities").get()
                    .getBooleanValue("cancel").get());
            writer.write("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"chat\",\"params\":{"
                    + "\"sessionId\":\"ide-cancel-1\",\"text\":\"wait for cancel\"}}\n");
            writer.flush();
            assertTrue(entered.await(30, TimeUnit.SECONDS), "IDE chat reached the model");
            writer.write("{\"jsonrpc\":\"2.0\",\"method\":\"session/cancel\",\"params\":{"
                    + "\"sessionId\":\"ide-cancel-1\"}}\n");
            writer.flush();
            NObjectElement done = readUntilId(reader, "2", new ArrayList<>());
            assertNotNull(done);
            assertEquals("INTERRUPTED", done.getObject("result").get().getStringValue("status").get());
        } finally {
            release.countDown();
            writer.close();
            reader.close();
            server.join(5000);
        }
    }

    @Test
    void ideAdapterLoadsPersistedSessionAndReturnsHistory() throws Exception {
        Path dir = Files.createTempDirectory("naru-ide-history-");
        NaruModelConfig model = rememberingModel("ide-history-" + System.nanoTime());
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        PipedInputStream in = new PipedInputStream();
        PipedOutputStream toAdapter = new PipedOutputStream(in);
        PipedInputStream fromAdapter = new PipedInputStream();
        PipedOutputStream adapterOut = new PipedOutputStream(fromAdapter);
        Thread first = new Thread(() -> {
            Nuts.require();
            try {
                new NaruIdeAdapter(ws, model, in, adapterOut).run();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, "ide-history-first");
        first.start();
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(toAdapter, StandardCharsets.UTF_8));
        BufferedReader reader = new BufferedReader(new InputStreamReader(fromAdapter, StandardCharsets.UTF_8));
        try {
            writer.write("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"chat\",\"params\":{"
                    + "\"sessionId\":\"ide-history-1\",\"cwd\":\""
                    + dir.toString().replace("\\", "\\\\") + "\",\"text\":\"remember alpha\"}}\n");
            writer.flush();
            NObjectElement chat = readUntilId(reader, "1", new ArrayList<>());
            assertNotNull(chat);
            assertEquals("alpha remembered", chat.getObject("result").get().getStringValue("answer").get());
        } finally {
            writer.close();
            reader.close();
            first.join(5000);
        }

        NaruWorkspace ws2 = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        PipedInputStream in2 = new PipedInputStream();
        PipedOutputStream toAdapter2 = new PipedOutputStream(in2);
        PipedInputStream fromAdapter2 = new PipedInputStream();
        PipedOutputStream adapterOut2 = new PipedOutputStream(fromAdapter2);
        Thread second = new Thread(() -> {
            Nuts.require();
            try {
                new NaruIdeAdapter(ws2, model, in2, adapterOut2).run();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, "ide-history-second");
        second.start();
        BufferedWriter writer2 = new BufferedWriter(new OutputStreamWriter(toAdapter2, StandardCharsets.UTF_8));
        BufferedReader reader2 = new BufferedReader(new InputStreamReader(fromAdapter2, StandardCharsets.UTF_8));
        try {
            writer2.write("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}\n");
            writer2.flush();
            NObjectElement init = readUntilId(reader2, "1", new ArrayList<>());
            assertEquals(true, init.getObject("result").get().getObject("capabilities").get()
                    .getBooleanValue("history").get());
            assertEquals(true, init.getObject("result").get().getObject("capabilities").get()
                    .getBooleanValue("load").get());
            writer2.write("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"session/load\",\"params\":{"
                    + "\"sessionId\":\"ide-history-1\",\"cwd\":\""
                    + dir.toString().replace("\\", "\\\\") + "\"}}\n");
            writer2.flush();
            NObjectElement loaded = readUntilId(reader2, "2", new ArrayList<>());
            assertNotNull(loaded);
            assertEquals("ide-history-1", loaded.getObject("result").get().getStringValue("sessionId").get());
            writer2.write("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"session/history\",\"params\":{"
                    + "\"sessionId\":\"ide-history-1\"}}\n");
            writer2.flush();
            NObjectElement history = readUntilId(reader2, "3", new ArrayList<>());
            assertNotNull(history);
            String historyText = history.toString();
            assertTrue(historyText.contains("remember alpha"), historyText);
            assertTrue(historyText.contains("alpha remembered"), historyText);
            writer2.write("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"session/list\",\"params\":{}}\n");
            writer2.flush();
            NObjectElement listed = readUntilId(reader2, "4", new ArrayList<>());
            assertNotNull(listed);
            assertTrue(listed.toString().contains("ide-history-1"), listed.toString());
        } finally {
            writer2.close();
            reader2.close();
            second.join(5000);
        }
    }

    @Test
    void ideAdapterListsDecidesApprovalsAndQueriesPendingInputs() throws Exception {
        Path dir = Files.createTempDirectory("naru-ide-approvals-");
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        NaruSession seed = ws.newSession()
                .sessionDir(NPath.of(dir))
                .interaction(new NaruStreamInteraction(o -> { }))
                .build();
        NaruPermissionStore permissionStore = NaruPermissionStore.of(seed);
        assertNotNull(permissionStore);
        NaruPermissionRule ask = new NaruPermissionRule()
                .id("ide-ask-write")
                .resourceType(NaruResourceType.TOOL)
                .patterns("file_write")
                .actions(NaruAction.CALL)
                .effect(NaruAccessEffect.ASK);
        assertEquals(null, permissionStore.writeProjectRules(List.of(ask), NaruAccessEffect.ALLOW));

        String providerName = "ide-approval-" + System.nanoTime();
        NaruScriptedModelProvider provider = new NaruScriptedModelProvider(providerName)
                .callTool("write approved", "file_write",
                        Map.of("path", NElement.of("ide-approved.txt"),
                                "content", NElement.of("ok\n")),
                        result -> "done: " + result)
                .callTool("ask ide", "ask_user",
                        Map.of("question", NElement.of("What now?")),
                        result -> "answer: " + result);
        NExtensions.of().registerInstance(NaruModelProvider.class, provider);
        NaruModelConfig model = new NaruModelConfig(
                NaruModelKey.of(providerName + "/" + NaruScriptedModelProvider.DEFAULT_MODEL));

        java.nio.channels.Pipe toServerPipe = java.nio.channels.Pipe.open();
        java.io.InputStream in = java.nio.channels.Channels.newInputStream(toServerPipe.source());
        java.io.OutputStream toAdapter = java.nio.channels.Channels.newOutputStream(toServerPipe.sink());
        java.nio.channels.Pipe fromServerPipe = java.nio.channels.Pipe.open();
        java.io.OutputStream adapterOut = java.nio.channels.Channels.newOutputStream(fromServerPipe.sink());
        java.io.InputStream fromAdapter = java.nio.channels.Channels.newInputStream(fromServerPipe.source());
        Thread server = new Thread(() -> {
            Nuts.require();
            try {
                new NaruIdeAdapter(ws, model, in, adapterOut).run();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, "ide-approval-test");
        server.start();
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(toAdapter, StandardCharsets.UTF_8));
        BufferedReader reader = new BufferedReader(new InputStreamReader(fromAdapter, StandardCharsets.UTF_8));
        try {
            writer.write("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"chat\",\"params\":{"
                    + "\"sessionId\":\"ide-appr-1\",\"cwd\":\""
                    + dir.toString().replace("\\", "\\\\") + "\",\"text\":\"write approved\"}}\n");
            writer.flush();
            NObjectElement first = readUntilId(reader, "1", new ArrayList<>());
            assertNotNull(first);
            assertTrue(first.toString().contains("APPROVAL REQUIRED"), first.toString());
            assertFalse(Files.exists(dir.resolve("ide-approved.txt")));

            writer.write("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"session/approvals\",\"params\":{\"sessionId\":\"ide-appr-1\"}}\n");
            writer.flush();
            NObjectElement listing = readUntilId(reader, "2", new ArrayList<>());
            assertNotNull(listing);
            NElement tickets = listing.getObject("result").get().get("tickets").orNull();
            assertNotNull(tickets);
            assertFalse(tickets.asArray().get().children().isEmpty(), listing.toString());
            NObjectElement ticket = tickets.asArray().get().children().get(0).asObject().get();
            String ticketId = ticket.getStringValue("id").get();
            assertEquals("PENDING", ticket.getStringValue("status").get());

            writer.write("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"session/approval/decide\",\"params\":{"
                    + "\"sessionId\":\"ide-appr-1\",\"ticket\":\"" + ticketId
                    + "\",\"approve\":true,\"always\":false}}\n");
            writer.flush();
            NObjectElement decided = readUntilId(reader, "3", new ArrayList<>());
            assertNotNull(decided);
            assertEquals("APPROVED_ONCE", decided.getObject("result").get().getObject("ticket").get()
                    .getStringValue("status").get());

            writer.write("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"chat\",\"params\":{"
                    + "\"sessionId\":\"ide-appr-1\",\"text\":\"write approved\"}}\n");
            writer.flush();
            NObjectElement second = readUntilId(reader, "4", new ArrayList<>());
            assertNotNull(second);
            assertTrue(second.toString().contains("done:"), second.toString());
            assertTrue(Files.exists(dir.resolve("ide-approved.txt")));

            writer.write("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"chat\",\"params\":{"
                    + "\"sessionId\":\"ide-input-1\",\"cwd\":\""
                    + dir.toString().replace("\\", "\\\\") + "\",\"text\":\"ask ide\"}}\n");
            writer.flush();
            NObjectElement asked = readUntilId(reader, "5", new ArrayList<>());
            assertNotNull(asked);
            NElement pending = asked.getObject("result").get().get("pendingInputs").orNull();
            assertNotNull(pending);
            assertFalse(pending.asArray().get().children().isEmpty(), asked.toString());
            String requestId = pending.asArray().get().children().get(0).asObject().get()
                    .getStringValue("requestId").get();

            writer.write("{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"session/inputs\",\"params\":{\"sessionId\":\"ide-input-1\"}}\n");
            writer.flush();
            NObjectElement inputs = readUntilId(reader, "6", new ArrayList<>());
            assertNotNull(inputs);
            assertTrue(inputs.toString().contains("What now?"), inputs.toString());
            assertTrue(inputs.toString().contains(requestId), inputs.toString());

            writer.write("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"chat\",\"params\":{"
                    + "\"sessionId\":\"ide-input-1\",\"text\":\"Ada\",\"requestId\":\""
                    + requestId + "\"}}\n");
            writer.flush();
            NObjectElement answered = readUntilId(reader, "7", new ArrayList<>());
            assertNotNull(answered);
            assertTrue(answered.toString().contains("answer: Ada"), answered.toString());
        } finally {
            writer.close();
            reader.close();
            server.join(5000);
        }
    }

    @Test
    void ideAdapterHandlesChatAndReturnsSessionAndAnswer() throws Exception {
        Path dir = Files.createTempDirectory("naru-ide-");
        NExtensions.of().registerInstance(NaruModelProvider.class, offlineModel());
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        PipedInputStream in = new PipedInputStream();
        PipedOutputStream toAdapter = new PipedOutputStream(in);
        PipedInputStream fromAdapter = new PipedInputStream();
        PipedOutputStream adapterOut = new PipedOutputStream(fromAdapter);
        Thread server = new Thread(() -> {
            Nuts.require();
            try {
                new NaruIdeAdapter(ws, scriptedModel(), in, adapterOut).run();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, "ide-test");
        server.start();
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(toAdapter, StandardCharsets.UTF_8));
        BufferedReader reader = new BufferedReader(new InputStreamReader(fromAdapter, StandardCharsets.UTF_8));
        try {
            writer.write("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}\n");
            writer.flush();
            NObjectElement init = readUntilId(reader, "1", new ArrayList<>());
            assertNotNull(init);
            assertEquals(true, init.getObject("result").get().getObject("capabilities").get()
                    .getBooleanValue("chat").get());

            writer.write("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"chat\",\"params\":{"
                    + "\"sessionId\":\"ide-1\",\"text\":\"Hi, my name is Linus.\","
                    + "\"context\":{\"file\":\"Main.java\",\"languageId\":\"java\",\"selectionText\":\"int x = 1;\"}}}\n");
            writer.flush();
            NObjectElement chat = readUntilId(reader, "2", new ArrayList<>());
            assertNotNull(chat);
            assertNotNull(chat.get("result").orNull(), "chat response should be a result: " + chat);
            assertEquals("Nice to meet you, Linus!", chat.getObject("result").get().getStringValue("answer").get());
            assertEquals("ide-1", chat.getObject("result").get().getStringValue("sessionId").get());
        } finally {
            writer.close();
            reader.close();
            server.join(5000);
        }
    }

    private static NObjectElement readUntilId(BufferedReader reader, String id, List<NObjectElement> notifications) throws Exception {
        String line;
        while ((line = reader.readLine()) != null) {
            NObjectElement o = NElementReader.ofJson().read(line).asObject().orNull();
            if (o == null) continue;
            if (id.equals(jsonId(o))) return o;
            notifications.add(o);
        }
        return null;
    }
}
