package net.thevpc.naru.ext.models.gemini;

import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruCachingMode;
import net.thevpc.naru.api.model.NaruEmbeddingProtocol;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelCapabilities;
import net.thevpc.naru.api.model.NaruModelParamDeclaration;
import net.thevpc.naru.api.model.NaruRegistrationFields;
import net.thevpc.naru.ext.models.NaruModelCapabilitiesImpl;
import net.thevpc.naru.ext.models.gemini.NaruModelProtocolGeminiNative;
import net.thevpc.naru.ext.models.openai.AbstractOpenAICompatProvider;
import net.thevpc.naru.ext.models.openai.NaruModelProtocolOpenAICompat;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.log.NLog;
import net.thevpc.nuts.net.NHttpClient;
import net.thevpc.nuts.net.NHttpRequest;
import net.thevpc.nuts.net.NHttpResponse;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.time.NDuration;
import net.thevpc.nuts.util.NBlankable;
import net.thevpc.nuts.util.NOptional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Gemini provider — talks to Google AI Studio through the OpenAI-compatible router
 * (its default wire), or through the native {@code generateContent} API when the
 * registration pins {@code --protocol=gemini}.
 *
 * <p>Endpoint: POST {baseUrl}/chat/completions (default wire)
 * <p>Default baseUrl: https://generativelanguage.googleapis.com/v1beta/openai
 */
public class NaruGeminiProvider extends AbstractOpenAICompatProvider {
    private static final List<String> FALLBACK_MODELS = List.of(
            "gemini-3.8-flash",
            "gemini-3.7-flash",
            "gemini-3.5-flash",
            "gemini-3.1-pro"
            // gemini-1.5-pro removed: shut down, all requests now 404
            // gemini-2.5-pro / gemini-2.5-flash removed: scheduled shutdown Oct 16, 2026 —
            //   re-add only with a removal date reminder if you need a transition window
    );
    private volatile List<String> cachedLiveModels;
    private volatile long cachedLiveModelsAt = 0L;
    private static final long LIVE_MODELS_TTL_MS = 5 * 60 * 1000L;

    public NaruGeminiProvider() {
        super("gemini",new String[]{"GEMINI_API_KEY"});

    }


    @Override
    public List<NaruModelParamDeclaration> paramDeclarations() {
        return List.of(
                NaruModelParamDeclaration.of("cacheTtl", "Cache TTL",
                                "Lifetime of native Gemini CachedContent resources (duration word, e.g. 300s)",
                                NaruRegistrationFields.Kind.TEXT));
    }

    @Override
    protected String baseUrl(NaruModelContext context) {
        // §6: the registration's own url (a proxy in front of Google, a
        // regional endpoint) beats the fixed default
        return configValue("url", context)
                .orElse("https://generativelanguage.googleapis.com/v1beta/openai");
    }

    @Override
    public NOptional<NaruEmbeddingProtocol> getEmbeddingProtocol(NaruModelConfig model, NaruModelContext context) {
        if (!model.provider().equals(name())) {
            return NOptional.ofNamedEmpty("embeddings for " + model);
        }
        if (NaruModelProtocolGeminiNative.PROTOCOL_ID.equalsIgnoreCase(resolvedProtocolId(context))) {
            return NOptional.of(new NaruGeminiEmbeddingProtocol(this, model));
        }
        return super.getEmbeddingProtocol(model, context);
    }

    @Override
    public Set<String> supportedProtocols() {
        // the OpenAI-compatible router (default) or the native generateContent
        // API — which is the only wire with CachedContent resource caching.
        return Set.of(NaruModelProtocolOpenAICompat.PROTOCOL_ID, NaruModelProtocolGeminiNative.PROTOCOL_ID);
    }


    /**
     * Statically maps model limits since cloud-hosted capabilities cannot be polled natively.
     * Under the native gemini wire the supposedly-reportable caching mode becomes
     * EXPLICIT_RESOURCE ({@code CachedContent} resources); the OpenAI-compatible
     * route can only do automatic prefix caching.
     */
    @Override
    protected NaruModelCapabilities resolveCapabilities(String modelName, NaruModelContext context) {
        boolean vision = true;
        boolean tools = true;
        boolean thinking = modelName.contains("pro");
        String lower = modelName == null ? "" : modelName.toLowerCase(java.util.Locale.ROOT);
        boolean embedding = lower.contains("embed");
        long contextLength = 1048576L; // 1M tokens standard for current Flash and 2.x Pro lines
        if (modelName.contains("1.5-pro")) {
            contextLength = 2097152L; // legacy 1.5 Pro exposed a 2M-token window
        } else if (embedding) {
            contextLength = 2048L; // embedding input limit
        }

        return new NaruModelCapabilitiesImpl(vision, tools, thinking, embedding, contextLength,
                NaruModelProtocolGeminiNative.PROTOCOL_ID.equalsIgnoreCase(resolvedProtocolId(context))
                        ? NaruCachingMode.EXPLICIT_RESOURCE
                        : NaruCachingMode.AUTOMATIC_PREFIX);
    }

    @Override
    public List<String> findModelIds(NaruModelContext context) {
        return findModelIdsWithLiveFallback(context, FALLBACK_MODELS);
    }

}
