package net.thevpc.naru.ext.models.test;

import com.sun.net.httpserver.HttpServer;
import net.thevpc.naru.api.model.*;
import net.thevpc.naru.ext.models.custom.NaruCustomProvider;
import net.thevpc.naru.ext.models.gemini.NaruGeminiProvider;
import net.thevpc.naru.ext.models.ollama.NaruOllamaProvider;
import net.thevpc.nuts.Nuts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Naru OpenAI-compatible embeddings and logprobs pass-through. */
public class NaruEmbeddingAndLogprobsTest {
    private HttpServer server;
    private String base;
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private final AtomicReference<String> lastAuth = new AtomicReference<>();
    private final AtomicReference<List<String>> lastContentType = new AtomicReference<>(List.of());

    @BeforeAll
    static void nuts() {
        Nuts.require();
    }

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            lastPath.set(ex.getRequestURI().getPath());
            List<String> contentType = ex.getRequestHeaders().get("Content-Type");
            lastContentType.set(contentType == null ? List.of() : List.copyOf(contentType));
            String auth = ex.getRequestHeaders().getFirst("x-goog-api-key");
            if (auth == null) {
                auth = ex.getRequestHeaders().getFirst("Authorization");
            }
            lastAuth.set(auth);
            lastBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String resp;
            if (ex.getRequestURI().getPath().endsWith("/embeddings")) {
                resp = "{\"model\":\"nomic-embed-text\",\"data\":[{\"index\":0,\"embedding\":[0.1,0.2,0.3]},"
                        + "{\"index\":1,\"embedding\":[0.4,0.5,0.6]}],\"usage\":{\"prompt_tokens\":4,\"total_tokens\":4}}";
            } else if (ex.getRequestURI().getPath().endsWith(":batchEmbedContents")) {
                resp = "{\"embeddings\":[{\"values\":[0.1,0.2,0.3]},{\"values\":[0.4,0.5,0.6]}],"
                        + "\"usageMetadata\":{\"promptTokenCount\":4}}";
            } else if (ex.getRequestURI().getPath().endsWith(":generateContent")) {
                resp = "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"bonjour\"}]},"
                        + "\"finishReason\":\"STOP\",\"logprobsResult\":{\"chosenCandidates\":["
                        + "{\"token\":\"bon\",\"logProbability\":-0.25},{\"token\":\"jour\",\"logProbability\":-0.5}]}}],"
                        + "\"usageMetadata\":{\"promptTokenCount\":10,\"candidatesTokenCount\":2,\"totalTokenCount\":12}}";
            } else if (ex.getRequestURI().getPath().endsWith("/api/chat")) {
                resp = "{\"model\":\"qwen2.5:7b\",\"message\":{\"role\":\"assistant\",\"content\":\"salut\"},"
                        + "\"done\":true,\"done_reason\":\"stop\",\"prompt_eval_count\":8,\"eval_count\":2,"
                        + "\"logprobs\":[{\"token\":\"sa\",\"logprob\":-0.1,\"top_logprobs\":[]},"
                        + "{\"token\":\"lut\",\"logprob\":-0.2,\"top_logprobs\":[]}]}";
            } else if (ex.getRequestURI().getPath().endsWith("/api/show")) {
                resp = "{\"capabilities\":[\"completion\",\"tools\"]}";
            } else {
                resp = "{\"model\":\"qwen2.5:7b\",\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"bonjour\"},"
                        + "\"finish_reason\":\"stop\",\"logprobs\":{\"content\":[{\"logprob\":-0.25},{\"logprob\":-0.5}]}}],"
                        + "\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":3,\"total_tokens\":13}}";
            }
            byte[] out = resp.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, out.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(out);
            }
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private NaruModelProvider instance() {
        NaruModelProvider p = new NaruCustomProvider().newInstance("llm_test");
        p.setParam("url", base);
        p.setParam("protocol", "openai");
        p.setParam("apiKey", "sk-secret-naru");
        return p;
    }

    @Test
    void chatRequestsAndParsesLogprobs() {
        NaruModelProvider p = instance();
        NaruModelContext ctx = NaruModelContext.standalone(Map.of());
        NaruModelConfig config = new NaruModelConfig(p.name(), "qwen2.5:7b").withMaxTokens(32).withLogprobs(true);
        NaruModelProtocol protocol = p.getProtocol(config, ctx).get();
        NaruResponse response = protocol.chat(new NaruModelRequest(List.of(NaruMessage.user("hello")), Map.of()), ctx);
        assertEquals("bonjour", response.getMessage().getFilteredContent());
        assertEquals(10, response.getPromptTokens());
        assertEquals(3, response.getEvalTokens());
        assertEquals(List.of(-0.25, -0.5), response.getLogprobs());
        assertTrue(lastPath.get().endsWith("/chat/completions"));
        assertTrue(lastBody.get().contains("logprobs"));
        assertEquals("Bearer sk-secret-naru", lastAuth.get());
        assertEquals(1, lastContentType.get().size(), "duplicate Content-Type headers are rejected by strict providers: " + lastContentType.get());
        assertTrue(lastContentType.get().get(0).toLowerCase().contains("application/json"));
    }

    @Test
    void customProviderReportsEmbeddingCapabilityForEmbeddingModels() {
        NaruModelProvider p = instance();
        NaruModelContext ctx = NaruModelContext.standalone(Map.of());
        assertTrue(p.getProtocol(new NaruModelConfig(p.name(), "nomic-embed-text"), ctx).isPresent());
        assertTrue(p.getEmbeddingProtocol(new NaruModelConfig(p.name(), "nomic-embed-text"), ctx).isPresent());
    }

    @Test
    void embeddingsAreBatchedAndReturnVectorsAndDimension() {
        NaruModelProvider p = instance();
        NaruModelContext ctx = NaruModelContext.standalone(Map.of());
        NaruModelConfig config = new NaruModelConfig(p.name(), "nomic-embed-text");
        NaruEmbeddingProtocol ep = p.getEmbeddingProtocol(config, ctx).get();
        NaruEmbeddingResponse r = ep.embed(new NaruEmbeddingRequest(List.of("a", "b"), 3), ctx);
        assertEquals(2, r.vectors().length);
        assertEquals(3, r.dimension());
        assertArrayEquals(new double[]{0.1, 0.2, 0.3}, r.vectors()[0], 0.0001);
        assertArrayEquals(new double[]{0.4, 0.5, 0.6}, r.vectors()[1], 0.0001);
        assertEquals("nomic-embed-text", r.model());
        assertEquals(4, r.promptTokens());
        assertTrue(lastPath.get().endsWith("/embeddings"));
        assertEquals("Bearer sk-secret-naru", lastAuth.get());
        assertTrue(lastBody.get().contains("dimensions"));
        assertTrue(lastBody.get().contains("a") && lastBody.get().contains("b"));
    }

    @Test
    void geminiNativeEmbeddingsUseBatchEmbedContentsAndApiKeyHeader() {
        NaruModelProvider gemini = new NaruGeminiProvider().newInstance("llm_gem");
        gemini.setParam("url", base);
        gemini.setParam("protocol", "gemini");
        gemini.setParam("apiKey", "gem-key-secret");
        NaruModelContext ctx = NaruModelContext.standalone(Map.of());
        NaruModelConfig config = new NaruModelConfig(gemini.name(), "text-embedding-004");
        assertTrue(gemini.getEmbeddingProtocol(config, ctx).isPresent());
        NaruEmbeddingResponse r = gemini.getEmbeddingProtocol(config, ctx).get()
                .embed(new NaruEmbeddingRequest(List.of("a", "b"), 3), ctx);
        assertEquals(2, r.vectors().length);
        assertEquals(3, r.dimension());
        assertArrayEquals(new double[]{0.1, 0.2, 0.3}, r.vectors()[0], 0.0001);
        assertArrayEquals(new double[]{0.4, 0.5, 0.6}, r.vectors()[1], 0.0001);
        assertEquals(4, r.promptTokens());
        assertTrue(lastPath.get().endsWith("/v1beta/models/text-embedding-004:batchEmbedContents"));
        assertEquals("gem-key-secret", lastAuth.get());
        assertTrue(lastBody.get().contains("outputDimensionality"));
        assertTrue(lastBody.get().contains("models/text-embedding-004"));
    }

    @Test
    void logprobsSurviveConfigElementRoundTrip() {
        NaruModelProvider p = instance();
        NaruModelConfig config = new NaruModelConfig(p.name(), "qwen2.5:7b").withLogprobs(true);
        NaruModelConfig parsed = NaruModelConfig.of(config.toElement()).get();
        assertEquals(Boolean.TRUE, parsed.logprobs());
        assertTrue(config.toElement().toString().contains("logprobs"));
    }

    @Test
    void geminiNativeChatRequestsAndParsesLogprobs() {
        NaruModelProvider p = new NaruGeminiProvider().newInstance("llm_gem_chat");
        p.setParam("url", base);
        p.setParam("protocol", "gemini");
        NaruModelContext ctx = NaruModelContext.standalone(Map.of());
        NaruModelConfig config = new NaruModelConfig(p.name(), "gemini-2.5-flash").withLogprobs(true);
        NaruResponse response = p.getProtocol(config, ctx).get()
                .chat(new NaruModelRequest(List.of(NaruMessage.user("hello")), Map.of()), ctx);
        assertEquals("bonjour", response.getMessage().getFilteredContent());
        assertEquals(List.of(-0.25, -0.5), response.getLogprobs());
        assertTrue(lastPath.get().endsWith("/v1beta/models/gemini-2.5-flash:generateContent"));
        assertTrue(lastBody.get().contains("responseLogprobs"));
        assertTrue(lastBody.get().contains("logprobs"));
    }

    @Test
    void ollamaNativeChatRequestsAndParsesLogprobs() {
        NaruModelProvider p = new NaruOllamaProvider().newInstance("llm_ollama");
        p.setParam("url", base);
        NaruModelContext ctx = NaruModelContext.standalone(Map.of());
        NaruModelConfig config = new NaruModelConfig(p.name(), "qwen2.5:7b")
                .withLogprobs(true).withMaxTokens(16);
        NaruResponse response = p.getProtocol(config, ctx).get()
                .chat(new NaruModelRequest(List.of(NaruMessage.user("hello")), Map.of()), ctx);
        assertEquals("salut", response.getMessage().getFilteredContent());
        assertEquals(List.of(-0.1, -0.2), response.getLogprobs());
        assertTrue(lastPath.get().endsWith("/api/chat"));
        assertTrue(lastBody.get().contains("logprobs"));
        assertTrue(lastBody.get().contains("top_logprobs"));
    }

    @Test
    void anthropicWireHasNoEmbeddingProtocol() {
        NaruModelProvider custom = new NaruCustomProvider().newInstance("llm_anth");
        custom.setParam("url", base);
        custom.setParam("protocol", "anthropic");
        NaruModelContext ctx = NaruModelContext.standalone(Map.of());
        assertFalse(custom.getEmbeddingProtocol(new NaruModelConfig(custom.name(), "claude-3-5-sonnet"), ctx).isPresent());
    }
}
