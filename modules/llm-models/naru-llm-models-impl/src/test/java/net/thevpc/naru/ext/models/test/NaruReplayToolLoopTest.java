package net.thevpc.naru.ext.models.test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruModelProtocol;
import net.thevpc.naru.api.model.NaruModelRequest;
import net.thevpc.naru.api.model.NaruResponse;
import net.thevpc.naru.api.model.NaruToolCall;
import net.thevpc.naru.api.model.NaruToolDefinition;
import net.thevpc.naru.api.model.NaruToolDefinitionFunction;
import net.thevpc.naru.api.registry.NaruToolParameter;
import net.thevpc.naru.ext.models.deepseek.NaruDeepSeekProvider;
import net.thevpc.naru.ext.models.kimi.NaruKimiProvider;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NObjectElement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Scripted two-turn tool loop for the providers that require assistant
 * reasoning_content replay on a tool-carrying request. The server asserts the
 * replayed field exactly; this covers the request shape without live keys.
 */
class NaruReplayToolLoopTest {

    private HttpServer server;

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    private String startServer(List<String> requestBodies) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/chat/completions", (HttpExchange exchange) -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requestBodies.add(body);
            String response;
            if (requestBodies.size() == 1) {
                response = "{\"choices\":[{\"finish_reason\":\"tool_calls\",\"message\":{"
                        + "\"role\":\"assistant\",\"content\":\"\","
                        + "\"reasoning_content\":\"reasoning-step-1\","
                        + "\"tool_calls\":[{\"id\":\"call_1\",\"type\":\"function\","
                        + "\"function\":{\"name\":\"get_value\",\"arguments\":\"{\\\"key\\\":\\\"alpha\\\"}\"}}]}}]}";
            } else {
                response = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{"
                        + "\"role\":\"assistant\",\"content\":\"42\","
                        + "\"reasoning_content\":\"reasoning-step-2\"}}]}";
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static NaruModelRequest request(List<NaruMessage> messages, List<NaruToolDefinition> tools) {
        return new NaruModelRequest(messages, tools, Collections.emptyMap());
    }

    private static List<NaruToolDefinition> tools() {
        return List.of(new NaruToolDefinitionFunction("get_value", "Return a value",
                List.of(NaruToolParameter.string("key", "key", true).build())));
    }

    private static NObjectElement jsonBody(String raw) {
        try {
            return NElementReader.ofJson().read(raw).asObject().get();
        } catch (Exception e) {
            throw new RuntimeException("cannot parse request body: " + raw, e);
        }
    }

    private static void runLoop(String providerType, NaruModelProtocol protocol,
                                List<String> bodies, String expectedKeep) throws Exception {
        NaruModelContext thinkingOn = NaruModelContext.standalone(Map.of("model.thinking", "high"));
        NaruResponse first = protocol.chat(request(
                List.of(NaruMessage.user("Call get_value with key alpha")), tools()),
                thinkingOn);
        NaruMessage assistant = first.getMessage();
        assertNotNull(assistant);
        assertEquals("reasoning-step-1", assistant.getThinking());
        assertEquals(1, assistant.getToolCalls().size());
        NaruToolCall call = assistant.getToolCalls().get(0);
        assertEquals("call_1", call.getId());

        NaruResponse second = protocol.chat(request(
                        List.of(NaruMessage.user("Call get_value with key alpha"),
                                assistant,
                                NaruMessage.tool("get_value", "call_1", "alpha=42")),
                        tools()),
                thinkingOn);
        assertEquals("42", second.getMessage().getFilteredContent());
        assertEquals(2, bodies.size());

        NObjectElement body2 = jsonBody(bodies.get(1));
        NObjectElement replayedAssistant = body2.getArray("messages").get().children().get(1).asObject().get();
        assertEquals("reasoning-step-1", replayedAssistant.getStringValue("reasoning_content").orElse(null),
                providerType + " must replay reasoning_content unchanged");
        assertTrue(replayedAssistant.getArray("tool_calls").isPresent());
        if (expectedKeep != null) {
            assertEquals(expectedKeep, body2.getObject("thinking").get()
                    .getStringValue("keep").orElse(null), body2.toString());
        }
    }

    @Test
    void deepSeekToolLoopReplaysReasoningContent() throws Exception {
        List<String> bodies = new ArrayList<>();
        String base = startServer(bodies);
        NaruDeepSeekProvider provider = new NaruDeepSeekProvider();
        provider.setParam("url", base);
        NaruModelProtocol protocol = provider.getProtocol(
                new NaruModelConfig("deepseek", "deepseek-v4-pro").withMaxTokens(16000),
                NaruModelContext.standalone()).get();
        runLoop("deepseek", protocol, bodies, null);
        NObjectElement body1 = jsonBody(bodies.get(0));
        assertEquals("high", body1.getStringValue("reasoning_effort").orElse(null), body1.toString());
        assertEquals("enabled", body1.getObject("thinking").get().getStringValue("type").orElse(null));
        assertEquals(16000, body1.getIntValue("max_tokens").orElse(-1));
        assertEquals(16000, jsonBody(bodies.get(1)).getIntValue("max_tokens").orElse(-1));
    }

    @Test
    void kimiToolLoopReplaysReasoningContentAndK26PreservesThinking() throws Exception {
        List<String> bodies = new ArrayList<>();
        String base = startServer(bodies);
        NaruKimiProvider provider = new NaruKimiProvider();
        provider.setParam("url", base);
        NaruModelProtocol protocol = provider.getProtocol(
                new NaruModelConfig("kimi", "kimi-k2.6").withMaxTokens(16000),
                NaruModelContext.standalone()).get();
        runLoop("kimi-k2.6", protocol, bodies, "all");
        NObjectElement body1 = jsonBody(bodies.get(0));
        assertEquals("all", body1.getObject("thinking").get().getStringValue("keep").orElse(null));
        assertEquals("enabled", body1.getObject("thinking").get().getStringValue("type").orElse(null));
    }
}
