package net.thevpc.naru.agent;

import net.thevpc.naru.api.access.NaruAccessEffect;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruApprovalBroker;
import net.thevpc.naru.api.access.NaruPermissionRule;
import net.thevpc.naru.api.access.NaruPermissionStore;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelKey;
import net.thevpc.naru.api.model.NaruModelProvider;
import net.thevpc.naru.api.model.NaruScriptedModelProvider;
import net.thevpc.naru.api.registry.NaruConfigKey;
import net.thevpc.naru.api.server.NaruHttpTurnServer;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.ext.NExtensions;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves the complete dev feature set is usable from a plain library / web-app
 * embedding (no desktop/console), including headless HITL and approval endpoints.
 */
public class LibraryWebParityTest {

    @BeforeAll
    static void boot() {
        System.setProperty("java.awt.headless", "true");
        Nuts.require();
    }

    private static NaruScriptedModelProvider scripted(String name) {
        return new NaruScriptedModelProvider(name)
                .callTool("write via web", "file_write",
                        Map.of("path", NElement.of("web-created.txt"),
                                "content", NElement.of("hello from web\n")),
                        result -> "saved: " + result)
                .callTool("ask me", "ask_user",
                        Map.of("question", NElement.of("What is your name?")),
                        result -> "Thanks " + result)
                .callTool("approved write", "file_write",
                        Map.of("path", NElement.of("approved.txt"),
                                "content", NElement.of("approved by operator\n")),
                        result -> "approved-result: " + result)
                .callTool("second write", "file_write",
                        Map.of("path", NElement.of("approved.txt"),
                                "content", NElement.of("approved by operator\n")),
                        result -> "saved: " + result);
    }

    private static NaruModelConfig model(String provider) {
        return new NaruModelConfig(NaruModelKey.of(provider + "/" + NaruScriptedModelProvider.DEFAULT_MODEL));
    }

    @Test
    void libraryClasspathExposesFullFeatureSurfaceHeadless() throws Exception {
        Path dir = Files.createTempDirectory("naru-lib-parity-");
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        NaruSession session = ws.newSession()
                .sessionDir(NPath.of(dir))
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(true)
                .build();
        try {
            for (String tool : List.of("file_write", "file_read", "run_shell", "git_status",
                    "web_fetch", "browser_navigate", "browser_snapshot", "browser_screenshot",
                    "image_generate", "ask_user", "delegate_to_model", "plan_create",
                    "memory_search", "document_extract", "code_symbols")) {
                assertTrue(session.registry().findTool(tool).isPresent(),
                        "full feature tool missing from library classpath: " + tool);
            }
            List<String> keys = session.registry().configKeys().stream()
                    .map(NaruConfigKey::key).collect(Collectors.toList());
            assertTrue(keys.contains("naru.fs.lsp.commands"), keys.toString());
            assertTrue(keys.contains("naru.fs.format.commands"), keys.toString());
            assertTrue(keys.contains("naru.browser.backend"), keys.toString());
            assertTrue(keys.contains("naru.image.baseUrl"), keys.toString());
            assertTrue(keys.contains("naru.web.search.provider"), keys.toString());
            assertNotNull(NaruPermissionStore.of(session), "permissions extension is discovered headless");
            assertNotNull(NaruApprovalBroker.of(session), "approvals extension is discovered headless");
            assertNotNull(session.versionStore(), "session version store is available headless");
        } finally {
            try {
                session.stop();
            } catch (RuntimeException ignored) {
            }
        }
    }

    @Test
    void httpWebAdapterRunsToolsAndHumanInTheLoopHeadless() throws Exception {
        Path dir = Files.createTempDirectory("naru-web-parity-");
        String provider = "webparity" + System.nanoTime();
        NExtensions.of().registerInstance(NaruModelProvider.class, scripted(provider));
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        HttpClient client = HttpClient.newHttpClient();
        try (NaruHttpTurnServer server = new NaruHttpTurnServer(ws, "tok", model(provider)).start(0)) {
            String base = server.uri().toString();
            HttpResponse<String> created = send(client, "POST", base + "/sessions", "tok", "{\"id\":\"web-1\"}");
            assertEquals(200, created.statusCode(), created.body());

            HttpResponse<String> written = send(client, "POST", base + "/sessions/web-1/turns", "tok",
                    "{\"text\":\"please write via web\"}");
            assertEquals(200, written.statusCode(), written.body());
            NObjectElement writeBody = json(written.body());
            assertTrue(writeBody.getStringValue("answer").orElse("").contains("saved:"), written.body());
            Path out = dir.resolve("web-created.txt");
            assertTrue(Files.isRegularFile(out), "web tool call created the file");
            assertEquals("hello from web\n", Files.readString(out));

            HttpResponse<String> asked = send(client, "POST", base + "/sessions/web-1/turns", "tok",
                    "{\"text\":\"please ask me\"}");
            assertEquals(200, asked.statusCode(), asked.body());
            NObjectElement askBody = json(asked.body());
            String askStatus = askBody.getStringValue("status").orElse("");
            assertTrue("AWAITING_INPUT".equals(askStatus) || "HIBERNATED".equals(askStatus), asked.body());
            NElement pendingEl = askBody.get("pendingInputs").orNull();
            assertNotNull(pendingEl, asked.body());
            assertFalse(pendingEl.asArray().get().children().isEmpty(), asked.body());
            NObjectElement pending = pendingEl.asArray().get().children().get(0).asObject().get();
            String requestId = pending.getStringValue("requestId").get();
            assertTrue(pending.getStringValue("prompt").orElse("").contains("What is your name?"), asked.body());

            HttpResponse<String> listed = send(client, "GET", base + "/sessions/web-1/inputs", "tok", null);
            assertEquals(200, listed.statusCode(), listed.body());
            assertTrue(listed.body().contains(requestId), listed.body());

            HttpResponse<String> answered = send(client, "POST", base + "/sessions/web-1/inputs", "tok",
                    "{\"requestId\":\"" + requestId + "\",\"text\":\"Ada\"}");
            assertEquals(200, answered.statusCode(), answered.body());
            NObjectElement done = json(answered.body());
            assertEquals("Thanks Ada", done.getStringValue("answer").orElse(""), answered.body());
            String finalStatus = done.getStringValue("status").orElse("");
            assertTrue("COMPLETED".equals(finalStatus) || "HIBERNATED".equals(finalStatus), answered.body());
            assertEquals(0, done.get("pendingInputs").orNull().asArray().get().children().size(), answered.body());
        }
    }

    @Test
    void httpWebAdapterListsAndDecidesApprovals() throws Exception {
        Path dir = Files.createTempDirectory("naru-web-approvals-");
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(dir));
        // Seed the project permission file through the public API: ask approval for file_write.
        NaruSession seed = ws.newSession()
                .sessionDir(NPath.of(dir))
                .interaction(new NaruStreamInteraction(o -> { }))
                .build();
        NaruPermissionStore store = NaruPermissionStore.of(seed);
        assertNotNull(store);
        NaruPermissionRule ask = new NaruPermissionRule()
                .id("ask-file-write")
                .resourceType(NaruResourceType.TOOL)
                .patterns("file_write")
                .actions(NaruAction.CALL)
                .effect(NaruAccessEffect.ASK);
        assertEquals(null, store.writeProjectRules(List.of(ask), NaruAccessEffect.ALLOW));

        String provider = "approvalparity" + System.nanoTime();
        NExtensions.of().registerInstance(NaruModelProvider.class, scripted(provider));
        HttpClient client = HttpClient.newHttpClient();
        try (NaruHttpTurnServer server = new NaruHttpTurnServer(ws, "tok", model(provider)).start(0)) {
            String base = server.uri().toString();
            send(client, "POST", base + "/sessions", "tok", "{\"id\":\"appr-1\"}");
            HttpResponse<String> first = send(client, "POST", base + "/sessions/appr-1/turns", "tok",
                    "{\"text\":\"approved write\"}");
            assertEquals(200, first.statusCode(), first.body());
            assertTrue(first.body().contains("APPROVAL REQUIRED"), first.body());
            assertFalse(Files.exists(dir.resolve("approved.txt")), "ASK must block the write");

            HttpResponse<String> listed = send(client, "GET", base + "/sessions/appr-1/approvals", "tok", null);
            assertEquals(200, listed.statusCode(), listed.body());
            NObjectElement listing = json(listed.body());
            assertEquals(true, listing.getBooleanValue("available").get());
            NElement ticketsEl = listing.get("tickets").orNull();
            assertNotNull(ticketsEl, listed.body());
            assertFalse(ticketsEl.asArray().get().children().isEmpty(), listed.body());
            NObjectElement ticket = ticketsEl.asArray().get().children().get(0).asObject().get();
            String ticketId = ticket.getStringValue("id").get();
            assertEquals("PENDING", ticket.getStringValue("status").get());

            HttpResponse<String> decided = send(client, "POST",
                    base + "/sessions/appr-1/approvals/" + ticketId, "tok",
                    "{\"approve\":true,\"always\":false}");
            assertEquals(200, decided.statusCode(), decided.body());
            assertEquals("APPROVED_ONCE", json(decided.body()).getObject("ticket").get()
                    .getStringValue("status").get());

            HttpResponse<String> second = send(client, "POST", base + "/sessions/appr-1/turns", "tok",
                    "{\"text\":\"second write\"}");
            assertEquals(200, second.statusCode(), second.body());
            assertTrue(second.body().contains("saved:"), second.body());
            assertTrue(Files.isRegularFile(dir.resolve("approved.txt")), "approved retry executes the tool");
        }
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

    private static NObjectElement json(String body) {
        return NElementReader.ofJson().read(body).asObject().get();
    }
}
