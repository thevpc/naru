package net.thevpc.naru.ext.models.test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.thevpc.naru.api.model.NaruCacheableContext;
import net.thevpc.naru.api.model.NaruCachingMode;
import net.thevpc.naru.api.model.NaruContextSegment;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.model.NaruModelCapabilities;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruModelRequest;
import net.thevpc.naru.api.model.NaruProviderRateLimitInfo;
import net.thevpc.naru.api.model.NaruResponse;
import net.thevpc.naru.api.model.NaruToolDefinition;
import net.thevpc.naru.api.model.NaruToolDefinitionFunction;
import net.thevpc.naru.api.registry.NaruSessionExtension;
import net.thevpc.naru.api.registry.NaruToolParameter;
import net.thevpc.naru.ext.models.NaruModelCapabilitiesImpl;
import net.thevpc.naru.ext.models.cache.NaruCacheBaseline;
import net.thevpc.naru.ext.models.cache.NaruModelCacheExtension;
import net.thevpc.naru.ext.models.gemini.NaruGeminiProvider;
import net.thevpc.naru.ext.models.gemini.NaruModelProtocolGeminiNative;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.util.NOptional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Drives the native Gemini CachedContent lifecycle against a real local HTTP
 * server: create on first use, reuse while the prefix is unchanged, replace
 * (delete + create) when it grows or diverges, recreate after expiry, and fall
 * back to an ordinary request when creation fails.
 */
public class NaruGeminiCachedContentHttpTest {

    private HttpServer server;
    private final List<String> createBodies = new ArrayList<>();
    private final List<String> generateBodies = new ArrayList<>();
    private final List<String> deletedPaths = new ArrayList<>();
    private final AtomicInteger nextId = new AtomicInteger();
    private final AtomicBoolean failCreate = new AtomicBoolean();

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    private String startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", (HttpExchange exchange) -> {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            int status = 200;
            String response;
            if ("POST".equals(method) && path.endsWith("/cachedContents")) {
                createBodies.add(requestBody);
                if (failCreate.get()) {
                    status = 400;
                    response = "{\"error\":{\"message\":\"too small to cache\"}}";
                } else {
                    String id = "cachedContents/c" + nextId.incrementAndGet();
                    String expiry = Instant.now().plus(1, ChronoUnit.HOURS).toString();
                    response = "{\"name\":\"" + id + "\",\"expireTime\":\"" + expiry + "\"}";
                }
            } else if ("DELETE".equals(method) && path.contains("/cachedContents/")) {
                deletedPaths.add(path);
                response = "{}";
            } else if ("POST".equals(method) && path.contains(":generateContent")) {
                generateBodies.add(requestBody);
                response = "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"ok\"}]},"
                        + "\"finishReason\":\"STOP\"}],\"usageMetadata\":{\"promptTokenCount\":10,"
                        + "\"candidatesTokenCount\":2,\"totalTokenCount\":12}}";
            } else {
                status = 404;
                response = "{\"error\":{\"message\":\"unexpected " + method + " " + path + "\"}}";
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static NaruModelCapabilities capabilities() {
        return new NaruModelCapabilitiesImpl(false, true, false, false, 1_000_000L,
                NaruCachingMode.EXPLICIT_RESOURCE);
    }

    private static NaruModelRequest request(NaruCacheableContext context) {
        return context.toRequest(Map.of()).withCacheableContext(context);
    }

    private static List<NaruToolDefinition> tools() {
        return List.of(new NaruToolDefinitionFunction("lookup", "look something up",
                List.of(NaruToolParameter.string("q", "query", true).build())));
    }

    private static NaruCacheableContext context(String firstAnswer, String secondQuestion) {
        return NaruCacheableContext.builder()
                .cacheableTools("tool-defs", tools())
                .cacheable("system", List.of(NaruMessage.system("You are NARU.")))
                .cacheable("turn-0", List.of(NaruMessage.user("first"), NaruMessage.assistant(firstAnswer)))
                .volatileMessages("turn-1", List.of(NaruMessage.user(secondQuestion)))
                .build();
    }

    private static NObjectElement json(String raw) {
        return NElementReader.ofJson().read(raw).asObject().get();
    }

    private final class TestContext implements NaruModelContext {
        private final NaruModelContext delegate;
        private final NaruModelCacheExtension cache;

        private TestContext(String baseUrl) {
            this.delegate = NaruModelContext.standalone(Map.of(
                    "gemini.url", baseUrl,
                    "gemini.apiKey", "test-key"));
            this.cache = new NaruModelCacheExtension();
        }

        @Override
        public NOptional<NElement> config(String key) {
            return delegate.config(key);
        }

        @Override
        public String envValue(String name) {
            return delegate.envValue(name);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T extends NaruSessionExtension> NOptional<T> sessionExtension(String name, Class<T> type) {
            if (NaruModelCacheExtension.NAME.equals(name) && type.isInstance(cache)) {
                return NOptional.of((T) cache);
            }
            return NOptional.ofNamedEmpty(name);
        }

        @Override
        public void reportRateLimits(NaruProviderRateLimitInfo info) {
            delegate.reportRateLimits(info);
        }

        @Override
        public void notice(NMsg message) {
            delegate.notice(message);
        }

        @Override
        public NOptional<NPath> sessionDir() {
            return delegate.sessionDir();
        }

        @Override
        public String sessionId() {
            return delegate.sessionId();
        }

        @Override
        public long taskId() {
            return delegate.taskId();
        }

        @Override
        public String taskName() {
            return delegate.taskName();
        }
    }

    private NaruModelProtocolGeminiNative protocol(String baseUrl) {
        NaruGeminiProvider provider = new NaruGeminiProvider();
        provider.setParam("url", baseUrl);
        provider.setParam("apiKey", "test-key");
        return new NaruModelProtocolGeminiNative(provider,
                new NaruModelConfig("gemini", "gemini-2.5-pro"),
                "gemini", "models", capabilities(), baseUrl);
    }

    @Test
    public void createsReusesReplacesAndExpiresCachedContent() throws Exception {
        String baseUrl = startServer();
        TestContext ctx = new TestContext(baseUrl);
        NaruModelProtocolGeminiNative protocol = protocol(baseUrl);

        // 1. cold: create resource from the stable prefix, send only the volatile tail
        NaruResponse first = protocol.chat(request(context("answer-0", "question-1")), ctx);
        Assertions.assertEquals("ok", first.getMessage().getFilteredContent());
        Assertions.assertEquals(1, createBodies.size());
        NObjectElement created = json(createBodies.get(0));
        Assertions.assertEquals("models/gemini-2.5-pro", created.getStringValue("model").orElse(null));
        Assertions.assertEquals(2, created.getArray("contents").get().children().size(),
                "cachedContent carries the completed turns only: " + created);
        Assertions.assertTrue(created.getObject("systemInstruction").isPresent(), created.toString());
        Assertions.assertTrue(created.getArray("tools").isPresent(), created.toString());

        NObjectElement body1 = json(generateBodies.get(0));
        Assertions.assertEquals("cachedContents/c1", body1.getStringValue("cachedContent").orElse(null));
        Assertions.assertEquals(1, body1.getArray("contents").get().children().size(),
                "the request sends only what the resource does not hold: " + body1);
        Assertions.assertTrue(body1.getObject("systemInstruction").isEmpty(),
                "systemInstruction is already inside the cached content: " + body1);
        Assertions.assertEquals("question-1", body1.getArray("contents").get().children().get(0)
                .asObject().get().getArray("parts").get().children().get(0)
                .asObject().get().getStringValue("text").orElse(null));

        // 2. same stable prefix: reuse c1 without creating or deleting anything
        protocol.chat(request(context("answer-0", "question-1b")), ctx);
        Assertions.assertEquals(1, createBodies.size(), "an unchanged stable prefix must reuse the resource");
        Assertions.assertTrue(deletedPaths.isEmpty(), "reuse must not delete the resource");
        Assertions.assertEquals("cachedContents/c1",
                json(generateBodies.get(1)).getStringValue("cachedContent").orElse(null));

        // 3. prefix grows (or changes): delete c1, create c2, send only the new tail
        NaruCacheableContext grown = NaruCacheableContext.builder()
                .cacheableTools("tool-defs", tools())
                .cacheable("system", List.of(NaruMessage.system("You are NARU.")))
                .cacheable("turn-0", List.of(NaruMessage.user("first"), NaruMessage.assistant("answer-0")))
                .cacheable("turn-1", List.of(NaruMessage.user("question-1"), NaruMessage.assistant("answer-1")))
                .volatileMessages("turn-2", List.of(NaruMessage.user("question-2")))
                .build();
        protocol.chat(request(grown), ctx);
        Assertions.assertEquals(2, createBodies.size());
        Assertions.assertEquals(1, deletedPaths.size());
        Assertions.assertTrue(deletedPaths.get(0).endsWith("/cachedContents/c1"), deletedPaths.toString());
        NObjectElement body3 = json(generateBodies.get(2));
        Assertions.assertEquals("cachedContents/c2", body3.getStringValue("cachedContent").orElse(null));
        Assertions.assertEquals(1, body3.getArray("contents").get().children().size());
        Assertions.assertEquals("question-2", body3.getArray("contents").get().children().get(0)
                .asObject().get().getArray("parts").get().children().get(0)
                .asObject().get().getStringValue("text").orElse(null));

        // 4. resource expires: rewrite its persisted expiry into the past
        TestContext expiredCtx = new TestContext(baseUrl);
        protocol.chat(request(context("answer-0", "question-3")), expiredCtx);
        Assertions.assertEquals(3, createBodies.size());
        Assertions.assertEquals("cachedContents/c3",
                json(generateBodies.get(3)).getStringValue("cachedContent").orElse(null));
        NaruCacheBaseline baseline = expiredCtx.cache.baseline("gemini", "gemini-2.5-pro",
                NaruCachingMode.EXPLICIT_RESOURCE);
        expiredCtx.cache.commitResource("gemini", "gemini-2.5-pro", NaruCachingMode.EXPLICIT_RESOURCE,
                "cachedContents/c3", 1L, baseline.getSegmentKeys(), System.currentTimeMillis());

        protocol.chat(request(context("answer-0", "question-4")), expiredCtx);
        Assertions.assertEquals(4, createBodies.size(),
                "an expired resource must not be reused");
        Assertions.assertEquals("cachedContents/c4",
                json(generateBodies.get(4)).getStringValue("cachedContent").orElse(null),
                "a fresh resource replaces the expired one");
    }

    @Test
    public void creationFailureFallsBackToAFullRequest() throws Exception {
        String baseUrl = startServer();
        failCreate.set(true);
        TestContext ctx = new TestContext(baseUrl);
        NaruModelProtocolGeminiNative protocol = protocol(baseUrl);

        NaruResponse response = protocol.chat(request(context("answer-0", "question-1")), ctx);
        Assertions.assertEquals("ok", response.getMessage().getFilteredContent());
        Assertions.assertEquals(1, createBodies.size());
        NObjectElement body = json(generateBodies.get(0));
        Assertions.assertTrue(body.getStringValue("cachedContent").isEmpty(),
                "a failed resource must not leave a reference in the request: " + body);
        Assertions.assertEquals(3, body.getArray("contents").get().children().size(),
                "fallback sends the complete conversation: " + body);
        Assertions.assertTrue(body.getObject("systemInstruction").isPresent());
        Assertions.assertTrue(body.getArray("tools").isPresent());
        NaruCacheBaseline baseline = ctx.cache.baseline("gemini", "gemini-2.5-pro",
                NaruCachingMode.EXPLICIT_RESOURCE);
        Assertions.assertTrue(baseline == null || baseline.getCachedResourceId() == null,
                "no resource id may be persisted after a failed creation");
    }
}
