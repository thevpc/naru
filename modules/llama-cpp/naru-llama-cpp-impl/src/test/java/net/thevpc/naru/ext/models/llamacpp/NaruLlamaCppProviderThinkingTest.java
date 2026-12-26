package net.thevpc.naru.ext.models.llamacpp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.model.NaruModelCapabilities;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruModelProtocol;
import net.thevpc.naru.api.model.NaruModelRequest;
import net.thevpc.naru.api.model.NaruThinkingCapability;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.util.NOptional;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * llama.cpp's {@code /props} is the only capability probe the local server
 * exposes; recent builds report {@code chat_template} and
 * {@code chat_template_caps.reasoning_effort_levels}. These tests pin the
 * detection, its fallback to the generic template-toggle preset, and that the
 * serialized fields are the documented ones ({@code reasoning_effort} or
 * {@code chat_template_kwargs.enable_thinking}). They also pin that a declared
 * capability wins over the probe.
 */
class NaruLlamaCppProviderThinkingTest {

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

    private static final class Fixture {
        final List<String> receivedBodies = new ArrayList<>();
        final AtomicReference<String> propsQuery = new AtomicReference<>();
        final AtomicInteger propsCalls = new AtomicInteger();
    }

    private String start(String propsJson, Fixture fixture) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/props", (HttpExchange exchange) -> {
            fixture.propsCalls.incrementAndGet();
            fixture.propsQuery.set(exchange.getRequestURI().getRawQuery());
            respond(exchange, 200, "application/json", propsJson);
        });
        server.createContext("/v1/chat/completions", (HttpExchange exchange) -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            fixture.receivedBodies.add(new String(body, StandardCharsets.UTF_8));
            respond(exchange, 200, "application/json",
                    "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"ok\"},"
                            + "\"finish_reason\":\"stop\"}]}");
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static void respond(HttpExchange exchange, int status, String contentType, String body)
            throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
        exchange.close();
    }

    private static NaruLlamaCppProvider provider(String baseUrl) {
        NaruLlamaCppProvider provider = new NaruLlamaCppProvider();
        provider.setParam("url", baseUrl);
        provider.setParam("maxRetries", "0");
        return provider;
    }

    private static NaruModelConfig config() {
        return new NaruModelConfig("llamacpp", "model-a");
    }

    private static void chatBody(NaruModelProtocol protocol, String thinking) {
        NaruModelContext context = thinking == null
                ? NaruModelContext.standalone()
                : NaruModelContext.standalone(Map.of("model.thinking", thinking));
        NaruModelRequest request = new NaruModelRequest(
                List.of(NaruMessage.user("hi")), Collections.emptyList(), Collections.emptyMap());
        protocol.chat(request, context);
    }

    private static NElement lastBody(Fixture fixture) {
        assertFalse(fixture.receivedBodies.isEmpty(), "no chat request was recorded");
        String raw = fixture.receivedBodies.get(fixture.receivedBodies.size() - 1);
        try {
            return NElementReader.ofJson().read(raw);
        } catch (Exception e) {
            throw new RuntimeException("cannot parse recorded request body: " + raw, e);
        }
    }

    @Test
    void propsReasoningEffortLevelsBecomeADocumentedLadder() throws Exception {
        String props = "{\"chat_template\":\"{% if enable_thinking %}...{% endif %}\","
                + "\"chat_template_caps\":{\"supports_reasoning_effort\":true,"
                + "\"reasoning_effort_levels\":[\"low\",\"medium\",\"high\"],"
                + "\"reasoning_effort_rejected\":[\"minimal\",\"xhigh\",\"max\"]}}";
        Fixture fixture = new Fixture();
        String base = start(props, fixture);
        NaruLlamaCppProvider provider = provider(base);
        NaruModelContext context = NaruModelContext.standalone();

        NaruModelProtocol protocol = provider.getProtocol(config(), context).get();
        NaruThinkingCapability c = protocol.getCapabilities().thinkingCapability();
        assertEquals(NaruThinkingCapability.ThinkingKind.TOGGLE, c.thinkingKind());
        assertEquals(NaruThinkingCapability.DepthKind.LADDER, c.depthKind());
        assertEquals(List.of("low", "medium", "high"), c.levels());
        assertTrue(c.canDisable());
        assertFalse(c.thinksByDefault());
        assertEquals("chat-template-reasoning-effort", c.wire());

        // The probe was addressed to this model and asked the router not to autoload.
        assertEquals(1, fixture.propsCalls.get());
        assertNotNull(fixture.propsQuery.get());
        assertTrue(fixture.propsQuery.get().contains("model=model-a"), fixture.propsQuery.get());
        assertTrue(fixture.propsQuery.get().contains("autoload=false"), fixture.propsQuery.get());
        NOptional<NaruModelCapabilities> cached =
                provider.cachedCapabilities("model-a", context);
        assertTrue(cached.isPresent(), "the probed shape is available without another network call");
        assertEquals(c.depthKind(), cached.get().thinkingCapability().depthKind());

        // Asking for the probed level sends the documented top-level field only.
        chatBody(protocol, "high");
        NElement highEl = lastBody(fixture);
        assertEquals("high", highEl.asObject().get().getStringValue("reasoning_effort").orElse(null), highEl.toString());
        assertFalse(highEl.asObject().get().get("chat_template_kwargs").isPresent(), highEl.toString());
        assertFalse(highEl.asObject().get().get("enable_thinking").isPresent(), highEl.toString());

        // A default with thinksByDefault=false is explicitly off; no invented startup flag.
        chatBody(protocol, null);
        NElement defEl = lastBody(fixture);
        assertEquals("none", defEl.asObject().get().getStringValue("reasoning_effort").orElse(null), defEl.toString());
        assertFalse(defEl.asObject().get().get("reasoning_budget").isPresent(), defEl.toString());

        // Repeated protocol/capability lookup does not probe again.
        provider.getProtocol(config(), context).get();
        assertEquals(1, fixture.propsCalls.get());
    }

    @Test
    void propsTemplateEnableThinkingBecomesTheTogglePresetShape() throws Exception {
        String props = "{\"chat_template\":\"{% if enable_thinking %}think{% endif %}\","
                + "\"chat_template_caps\":{\"supports_reasoning_effort\":false}}";
        Fixture fixture = new Fixture();
        String base = start(props, fixture);
        NaruLlamaCppProvider provider = provider(base);
        NaruModelProtocol protocol = provider.getProtocol(config(), NaruModelContext.standalone()).get();

        NaruThinkingCapability c = protocol.getCapabilities().thinkingCapability();
        assertEquals(NaruThinkingCapability.ThinkingKind.TOGGLE, c.thinkingKind());
        assertEquals(NaruThinkingCapability.DepthKind.NONE, c.depthKind());
        assertEquals("chat-template-enable-thinking", c.wire());

        chatBody(protocol, "high");
        NElement highEl = lastBody(fixture);
        assertEquals(Boolean.TRUE, highEl.asObject().get().getObject("chat_template_kwargs").get()
                .getBooleanValue("enable_thinking").orElse(null), highEl.toString());
        assertFalse(highEl.asObject().get().get("reasoning_effort").isPresent(), highEl.toString());
    }

    @Test
    void propsWithoutThinkingFallsBackToTheGenericPreset() throws Exception {
        Fixture fixture = new Fixture();
        String base = start("{\"chat_template\":\"plain\",\"chat_template_caps\":{}}", fixture);
        NaruLlamaCppProvider provider = provider(base);
        NaruModelProtocol protocol = provider.getProtocol(config(), NaruModelContext.standalone()).get();

        NaruThinkingCapability c = protocol.getCapabilities().thinkingCapability();
        assertEquals(NaruThinkingCapability.ThinkingKind.TOGGLE, c.thinkingKind());
        assertEquals(NaruThinkingCapability.DepthKind.NONE, c.depthKind());
        assertEquals("chat-template-enable-thinking", c.wire());
    }

    @Test
    void unreachablePropsFallsBackToTheGenericPresetWithoutFailing() throws Exception {
        // start and stop to obtain a loopback address that refuses immediately
        Fixture unused = new Fixture();
        String base = start("{}", unused);
        server.stop(0);
        server = null;

        NaruLlamaCppProvider provider = provider(base);
        NaruModelProtocol protocol = provider.getProtocol(config(), NaruModelContext.standalone()).get();
        NaruThinkingCapability c = protocol.getCapabilities().thinkingCapability();
        assertEquals(NaruThinkingCapability.ThinkingKind.TOGGLE, c.thinkingKind());
        assertEquals("chat-template-enable-thinking", c.wire());
    }

    @Test
    void declaredCapabilityOnTheLocalRegistrationWinsOverTheProbe() throws Exception {
        String props = "{\"chat_template\":\"{% if enable_thinking %}...{% endif %}\","
                + "\"chat_template_caps\":{\"supports_reasoning_effort\":true,"
                + "\"reasoning_effort_levels\":[\"low\",\"medium\",\"high\"]}}";
        Fixture fixture = new Fixture();
        String base = start(props, fixture);
        NaruLlamaCppProvider provider = provider(base);
        provider.setParam("thinkingCapability", "toggle;reasoning=optional;can-disable");

        NaruModelProtocol protocol = provider.getProtocol(config(), NaruModelContext.standalone()).get();
        NaruThinkingCapability c = protocol.getCapabilities().thinkingCapability();
        assertEquals(NaruThinkingCapability.ThinkingKind.TOGGLE, c.thinkingKind());
        assertEquals(NaruThinkingCapability.DepthKind.NONE, c.depthKind(),
                "the explicit declaration, not the probed ladder, is the active control");
        assertEquals(1, fixture.propsCalls.get(), "the probe still runs for capability facts but cannot win");
    }

    @Test
    void legacyProviderThinkingParamStillWinsOverDetection() throws Exception {
        String props = "{\"chat_template_caps\":{\"reasoning_effort_levels\":[\"low\",\"high\"]}}";
        Fixture fixture = new Fixture();
        String base = start(props, fixture);
        NaruLlamaCppProvider provider = provider(base);
        provider.setParam("thinking", "toggle;reasoning=optional;can-disable");

        NaruThinkingCapability c = provider.getProtocol(config(), NaruModelContext.standalone())
                .get().getCapabilities().thinkingCapability();
        assertEquals(NaruThinkingCapability.ThinkingKind.TOGGLE, c.thinkingKind());
        assertEquals(NaruThinkingCapability.DepthKind.NONE, c.depthKind());
    }

    @Test
    void parsePropsThinkingIgnoresMalformedEntriesAndDeduplicatesLevels() {
        NElement root;
        try {
            root = NElementReader.ofJson().read(
                    "{\"chat_template_caps\":{\"reasoning_effort_levels\":[\"low\",\"\",\"low\",\" high \"]}}");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        NaruThinkingCapability c = NaruLlamaCppProvider.parsePropsThinking(root);
        assertNotNull(c);
        assertEquals(List.of("low", "high"), c.levels());
    }
}
