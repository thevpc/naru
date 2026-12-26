package net.thevpc.naru.ext.models.ollama;

import com.sun.net.httpserver.HttpServer;
import net.thevpc.naru.api.model.NaruModelCapabilities;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruModelProtocol;
import net.thevpc.naru.api.model.NaruThinkingCapability;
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
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Live-observed Ollama /api/show thinking metadata (2026-12-25):
 * qwen3-coder:30b -> {values:[false], default:false};
 * qwen3.8:32k -> {values:[false,low,medium,xhigh], default:medium};
 * muse-glimmer:30b -> {values:[false,low,medium,high,max], default:high}.
 */
class NaruOllamaThinkingMetadataTest {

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

    private static NObjectElement obj(String json) throws Exception {
        return NElementReader.ofJson().read(json).asObject().get();
    }

    @Test
    void booleanFalseOnlyMeansTheModelCannotThink() throws Exception {
        NaruThinkingCapability c = NaruOllamaProvider.parseThinkingMetadata(
                obj("{\"thinking\":{\"values\":[false],\"default\":false}}"));
        assertFalse(c.isThinking());
        assertEquals(NaruThinkingCapability.Reasoning.NEVER, c.reasoning());
        assertEquals(NaruThinkingCapability.ThinkingKind.NONE, c.thinkingKind());
        assertEquals(NaruThinkingCapability.DepthKind.NONE, c.depthKind());
    }

    @Test
    void mixedValuesBecomeALadderAndRespectDefaultAndDisable() throws Exception {
        NaruThinkingCapability c = NaruOllamaProvider.parseThinkingMetadata(
                obj("{\"thinking\":{\"values\":[false,\"low\",\"medium\",\"xhigh\"],\"default\":\"medium\"}}"));
        assertTrue(c.isThinking());
        assertEquals(NaruThinkingCapability.ThinkingKind.TOGGLE, c.thinkingKind());
        assertEquals(NaruThinkingCapability.DepthKind.LADDER, c.depthKind());
        assertEquals(List.of("low", "medium", "xhigh"), c.levels());
        assertEquals("medium", c.defaultLevel());
        assertTrue(c.thinksByDefault());
        assertTrue(c.canDisable(), "the boolean false entry is the off switch");
        assertFalse(c.noneIsOff());

        NaruThinkingCapability defaultOff = NaruOllamaProvider.parseThinkingMetadata(
                obj("{\"thinking\":{\"values\":[false,\"low\",\"high\"],\"default\":false}}"));
        assertFalse(defaultOff.thinksByDefault());
        assertTrue(defaultOff.canDisable());
        assertNull(defaultOff.defaultLevel(), "a boolean false default is not a level name");
    }

    @Test
    void plainBooleanTogglesUseTheReportedDefault() throws Exception {
        NaruThinkingCapability always = NaruOllamaProvider.parseThinkingMetadata(
                obj("{\"thinking\":{\"values\":[true],\"default\":true}}"));
        assertTrue(always.thinksByDefault());
        assertFalse(always.canDisable());

        NaruThinkingCapability optional = NaruOllamaProvider.parseThinkingMetadata(
                obj("{\"thinking\":{\"values\":[true,false],\"default\":false}}"));
        assertFalse(optional.thinksByDefault());
        assertTrue(optional.canDisable());
    }

    @Test
    void providerShowMetadataWinsForNoThinkingAndRichLadders() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/show", exchange -> {
            String req = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String body;
            if (req.contains("qwen3-coder:30b")) {
                body = "{\"capabilities\":[\"completion\",\"tools\"],"
                        + "\"thinking\":{\"values\":[false],\"default\":false},"
                        + "\"details\":{\"family\":\"qwen3moe\"},\"model_info\":{},\"parameters\":\"\"}";
            } else {
                body = "{\"capabilities\":[\"completion\",\"vision\",\"tools\",\"thinking\"],"
                        + "\"thinking\":{\"values\":[false,\"low\",\"medium\",\"xhigh\"],\"default\":\"medium\"},"
                        + "\"details\":{\"family\":\"qwen3moe\"},\"model_info\":{},\"parameters\":\"\"}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();

        NaruOllamaProvider provider = new NaruOllamaProvider();
        provider.setParam("url", base);
        NaruModelContext context = NaruModelContext.standalone();

        NaruModelProtocol coder = provider.getProtocol(
                new NaruModelConfig("ollama", "qwen3-coder:30b"), context).get();
        NaruModelCapabilities coderCaps = coder.getCapabilities();
        assertFalse(coderCaps.isThinking(), "the generic qwen3* preset must not claim control on a non-thinking coder");
        assertFalse(coderCaps.thinkingCapability().isThinking());

        NaruModelProtocol qwen = provider.getProtocol(
                new NaruModelConfig("ollama", "qwen3.8:32k"), context).get();
        NaruThinkingCapability qwenCaps = qwen.getCapabilities().thinkingCapability();
        assertEquals(NaruThinkingCapability.DepthKind.LADDER, qwenCaps.depthKind());
        assertEquals(List.of("low", "medium", "xhigh"), qwenCaps.levels());
        assertEquals("medium", qwenCaps.defaultLevel());
        assertTrue(qwenCaps.canDisable());
    }
}
