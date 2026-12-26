package net.thevpc.naru.ext.models.gemini;

import net.thevpc.naru.api.model.NaruCachePlanView;
import net.thevpc.naru.api.model.NaruCachingMode;
import net.thevpc.naru.api.model.NaruContextSegment;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruModelCapabilities;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelProvider;
import net.thevpc.naru.api.model.NaruModelRequest;
import net.thevpc.naru.api.model.NaruModelRequestSerializer;
import net.thevpc.naru.api.model.NaruResponse;
import net.thevpc.naru.api.model.NaruStreamHandler;
import net.thevpc.naru.ext.models.NaruModelProtocolBase;
import net.thevpc.naru.ext.models.cache.NaruCacheBaseline;
import net.thevpc.naru.ext.models.cache.NaruCacheKeyChain;
import net.thevpc.naru.ext.models.cache.NaruCachePlan;
import net.thevpc.naru.ext.models.cache.NaruModelCacheExtension;
import net.thevpc.naru.ext.models.cache.NaruModelCaching;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementDeserializer;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NElementWriter;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.log.NLog;
import net.thevpc.nuts.net.NHttpClient;
import net.thevpc.nuts.net.NHttpRequest;
import net.thevpc.nuts.net.NHttpResponse;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.time.NDuration;
import net.thevpc.nuts.util.NBlankable;
import net.thevpc.nuts.util.NOptional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Native Gemini {@code generateContent} protocol.
 *
 * <p>Distinct from {@code NaruGeminiProvider}, which speaks Google's
 * OpenAI-compatible route. This one uses the first-class API, which is a
 * prerequisite for {@code EXPLICIT_RESOURCE} caching: the OpenAI-compatible
 * layer exposes no way to create or reference a {@code CachedContent} resource,
 * so it can only ever do automatic prefix caching.
 */
public class NaruModelProtocolGeminiNative extends NaruModelProtocolBase {

    /** The {@code --protocol=<wire>} id of this wire shape (design doc §8). */
    public static final String PROTOCOL_ID = "gemini";

    public static final String DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com";
    public static final String API_VERSION = "v1beta";

    public NaruModelProtocolGeminiNative(NaruModelProvider provider, NaruModelConfig model, String configPrefix,
                                         String chatPath, NaruModelCapabilities capabilities, String defaultBaseUrl) {
        this(provider, model, configPrefix, chatPath, capabilities, defaultBaseUrl, false, null);
    }

    public NaruModelProtocolGeminiNative(NaruModelProvider provider, NaruModelConfig model, String configPrefix,
                                         String chatPath, NaruModelCapabilities capabilities, String defaultBaseUrl,
                                         boolean local, NDuration defaultReadTimeout) {
        super(provider, model, configPrefix,
                chatPath != null ? chatPath : "models",
                capabilities,
                new NaruGeminiNativeRequestSerializer(),
                new NaruGeminiNativeResponseParser(),
                local, defaultReadTimeout);
    }

    /**
     * Gemini puts the model in the path, and uses a colon to select the action:
     * {@code models/gemini-2.5-pro:generateContent}.
     */
    @Override
    protected String chatPath(NaruModelContext context, Map<String, NElement> env) {
        String prefix = chatPath == null ? "models" : chatPath;
        while (prefix.endsWith("/")) {
            prefix = prefix.substring(0, prefix.length() - 1);
        }
        return prefix + "/" + model.model() + ":generateContent";
    }

    @Override
    protected String url(NaruModelContext context, Map<String, NElement> env) {
        // the base path includes the api version, which the OpenAI-compat
        // provider does not: /v1beta/openai vs /v1beta. The instance's own url
        // wins (§6); with none configured this protocol talks to Google itself —
        // never the ollama-ish localhost default of the base class.
        String u = configValue(context, "url").orElse(DEFAULT_BASE_URL);
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        if (u.endsWith("/" + API_VERSION)) {
            return u;
        }
        if (u.endsWith("/" + API_VERSION + "/openai")) {
            return u.substring(0, u.length() - "/openai".length());
        }
        return u + "/" + API_VERSION;
    }

    /**
     * Google's native API authenticates with the bare key in an
     * {@code x-goog-api-key} header (the OpenAI-compatible route uses Bearer).
     */
    @Override
    protected void prepareRequest(NHttpRequest request, NElement body, NaruModelContext context) {
        String apiKey = apiKey(context);
        if (!NBlankable.isBlank(apiKey)) {
            request.header("x-goog-api-key", apiKey);
        }
    }

    @Override
    protected String streamChatPath(NaruModelContext context, Map<String, NElement> env) {
        String prefix = chatPath == null ? "models" : chatPath;
        while (prefix.endsWith("/")) {
            prefix = prefix.substring(0, prefix.length() - 1);
        }
        return prefix + "/" + model.model() + ":streamGenerateContent";
    }

    @Override
    protected void prepareStreamRequest(NHttpRequest request, NElement body, NaruModelContext context) {
        prepareRequest(request, body, context);
        request.parameter("alt", "sse");
    }

    @Override
    public NaruResponse chatStream(NaruModelRequest request, NaruModelContext context,
                                   NaruStreamHandler handler) {
        if (!capabilities.isStreaming()) {
            return super.chatStream(request, context, handler);
        }
        return streamChat(request, context,
                new NaruGeminiNativeStreamParser(providerName(), handler, model));
    }

    // ── CachedContent resource lifecycle (EXPLICIT_RESOURCE) ─────────────────

    private record CachedResource(String id, long expiresAt) {
    }

    /**
     * Reuses a still-valid resource when it covers exactly the current stable
     * prefix; otherwise deletes the stale resource and creates a fresh one. Any
     * failure degrades to an ordinary uncached request rather than failing the
     * model call.
     */
    @Override
    protected NaruCachePlanView prepareCacheState(NaruModelRequest request, NaruCachePlanView plan,
                                                  NaruCachingMode mode, NaruModelContext context,
                                                  Map<String, NElement> env, boolean stream) {
        if (mode != NaruCachingMode.EXPLICIT_RESOURCE || context == null || request == null
                || request.cacheableContext() == null || request.cacheableContext().isEmpty()
                || !(plan instanceof NaruCachePlan cachePlan)) {
            return plan;
        }
        List<Integer> breakpoints = cachePlan.cacheBreakpoints(Integer.MAX_VALUE);
        List<NaruContextSegment> prefix = cachePlan.resourcePrefix(breakpoints);
        if (prefix.isEmpty()) {
            return cachePlan.withoutResource();
        }
        NaruModelCacheExtension cache = NaruModelCacheExtension.of(context);
        if (cache == null) {
            return plan;
        }
        List<String> prefixKeys = NaruCacheKeyChain.chain(prefix);
        String providerName = providerName();
        String modelName = model.model();
        NaruCacheBaseline baseline = cache.baseline(providerName, modelName, mode);
        long now = System.currentTimeMillis();
        String existingId = baseline == null ? null : baseline.getCachedResourceId();
        boolean existingUsable = baseline != null
                && baseline.isResourceUsable(now, NaruModelCaching.RESOURCE_SAFETY_MARGIN_MILLIS);

        if (existingId != null && !existingId.isBlank() && existingUsable
                && baseline.getSegmentKeys().equals(prefixKeys)) {
            return cachePlan.withResource(existingId, prefixKeys.size());
        }

        if (existingId != null && !existingId.isBlank()) {
            deleteCachedContent(context, env, existingId);
            cache.clearResource(providerName, modelName, mode);
        }

        NDuration ttl = cacheTtl(context);
        CachedResource created = createCachedContent(context, env, prefix, ttl);
        if (created == null) {
            // could not create (too small, unavailable, transient): send the full
            // request as usual and leave no stale resource id behind
            cache.clearResource(providerName, modelName, mode);
            return cachePlan.withoutResource();
        }
        cache.commitResource(providerName, modelName, mode, created.id(), created.expiresAt(),
                prefixKeys, now);
        return cachePlan.withResource(created.id(), prefixKeys.size());
    }

    /**
     * Resource mode records the resource's own prefix keys in
     * {@link #prepareCacheState}. Committing the whole current chain here would
     * make the next turn believe the resource covers segments it never held.
     * Only the fallback path (no resource was attached) records the chain.
     */
    @Override
    protected void commitCacheState(NaruModelRequest request, NaruCachePlanView plan,
                                    NaruCachingMode mode, NaruModelContext context) {
        if (mode == NaruCachingMode.EXPLICIT_RESOURCE
                && plan != null && plan.cachedResourceId() != null) {
            return;
        }
        super.commitCacheState(request, plan, mode, context);
    }

    private NDuration cacheTtl(NaruModelContext context) {
        return configValue(context, "cacheTtl").flatMap(NDuration::of)
                .orElse(NDuration.ofSeconds(3600));
    }

    private CachedResource createCachedContent(NaruModelContext context, Map<String, NElement> env,
                                               List<NaruContextSegment> prefix, NDuration ttl) {
        String ttlText = Math.max(1L, ttl.toMillis() / 1000L) + "s";
        long fallbackExpiry = System.currentTimeMillis() + Math.max(1000L, ttl.toMillis());
        try {
            NaruModelRequestSerializer ser = serializer;
            if (!(ser instanceof NaruGeminiNativeRequestSerializer geminiSerializer)) {
                return null;
            }
            NElement body = geminiSerializer.serializeCachedContent(prefix, model, ttlText);
            String json = NElementWriter.ofJson().formatPlain(body);
            NHttpClient http = NHttpClient.of()
                    .connectTimeout(connectTimeout(context, env))
                    .baseUri(url(context, env));
            NHttpRequest request = http.POST("cachedContents")
                    .timeout(readTimeout(context, env));
            request.requestBody(json.getBytes(StandardCharsets.UTF_8));
            request.contentType("application/json");
            prepareRequest(request, body, context);
            NHttpResponse response = request.run();
            String responseBody = response.contentAsString();
            if (response.isError()) {
                NLog.of(NaruModelProtocolGeminiNative.class).log(NMsg.ofC(
                        "Gemini cachedContent create failed (HTTP %s): %s",
                        response.statusCode(), responseBody).asWarning());
                return null;
            }
            NElement parsed = NElementReader.ofJson().read(responseBody);
            NObjectElement root = parsed == null ? null : parsed.asObject().orNull();
            String id = root == null ? null : root.getStringValue("name").orNull();
            if (id == null || id.isBlank()) {
                return null;
            }
            long expiresAt = fallbackExpiry;
            String expireText = root.getStringValue("expireTime").orNull();
            if (expireText != null && !expireText.isBlank()) {
                try {
                    expiresAt = Instant.parse(expireText).toEpochMilli();
                } catch (RuntimeException ignored) {
                    // keep the requested TTL as the fallback expiry
                }
            }
            return new CachedResource(id, expiresAt);
        } catch (RuntimeException ex) {
            NLog.of(NaruModelProtocolGeminiNative.class).log(NMsg.ofC(
                    "Gemini cachedContent create failed: %s", ex.getMessage()).asWarning());
            return null;
        }
    }

    private void deleteCachedContent(NaruModelContext context, Map<String, NElement> env, String id) {
        try {
            NHttpClient http = NHttpClient.of()
                    .connectTimeout(connectTimeout(context, env))
                    .baseUri(url(context, env));
            NHttpRequest request = http.DELETE(id)
                    .timeout(readTimeout(context, env));
            NElement body = NElement.ofObjectBuilder().build();
            prepareRequest(request, body, context);
            NHttpResponse response = request.run();
            if (response.isError()) {
                NLog.of(NaruModelProtocolGeminiNative.class).log(NMsg.ofC(
                        "Gemini cachedContent delete %s failed (HTTP %s)",
                        id, response.statusCode()).asDebug());
            }
        } catch (RuntimeException ex) {
            NLog.of(NaruModelProtocolGeminiNative.class).log(NMsg.ofC(
                    "Gemini cachedContent delete %s failed: %s", id, ex.getMessage()).asDebug());
        }
    }

    // ── Live-model listing facts (wire-level GETs, session-scoped) ─────────────

    /** Relative path of this wire's model-listing endpoint. */
    public static String modelsPath() {
        return API_VERSION + "/models";
    }

    /** Header name carrying the api key on wire-level GETs. */
    public static String authHeaderName() {
        return "x-goog-api-key";
    }

    /** Header value for a given api key (the bare key, unlike openai's Bearer). */
    public static String authHeaderValue(String apiKey) {
        return apiKey == null ? "" : apiKey;
    }

    /**
     * Parses a listing response into the model ids it registers: the native API
     * reports fully-qualified resource names ({@code models[].name} like
     * {@code models/gemini-2.5-pro}); the {@code models/} prefix is dropped.
     */
    public static List<String> parseModelIds(NElement root) {
        NOptional<NElement> modelsOpt = root == null ? NOptional.ofEmpty()
                : root.asObject().flatMap(o -> o.get("models"));
        if (!modelsOpt.isPresent() || !modelsOpt.get().isArray()) {
            return Collections.emptyList();
        }
        List<String> ids = new ArrayList<>();
        for (NElement item : modelsOpt.get().asArray().get()) {
            NOptional<String> name = item.asObject().flatMap(o -> o.get("name")).flatMap(NElement::asStringValue);
            if (!name.isPresent()) {
                continue;
            }
            String n = name.get();
            if (n.startsWith("models/")) {
                n = n.substring("models/".length());
            }
            if (!NBlankable.isBlank(n)) {
                ids.add(n);
            }
        }
        return ids;
    }
}
