package net.thevpc.naru.ext.models.openai;

import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.AbstractNaruModelProvider;
import net.thevpc.naru.api.model.NaruModelCapabilities;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruEmbeddingProtocol;
import net.thevpc.naru.api.model.NaruModelProtocol;
import net.thevpc.naru.api.model.NaruModelTimeouts;
import net.thevpc.naru.api.model.NaruThinkingCapability;
import net.thevpc.naru.ext.models.NaruModelCapabilitiesImpl;
import net.thevpc.naru.api.model.NaruThinkingPresets;
import net.thevpc.naru.ext.models.anthropic.NaruModelProtocolAnthropicCompat;
import net.thevpc.naru.ext.models.thinking.NaruOpenAiThinkingWire;
import net.thevpc.naru.ext.models.thinking.NaruThinkingWire;
import net.thevpc.naru.ext.models.thinking.NaruThinkingWireRegistry;
import net.thevpc.naru.ext.models.gemini.NaruModelProtocolGeminiNative;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.log.NLog;
import net.thevpc.nuts.net.NHttpClient;
import net.thevpc.nuts.net.NHttpCode;
import net.thevpc.nuts.net.NHttpRequest;
import net.thevpc.nuts.net.NHttpResponse;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.time.NDuration;
import net.thevpc.nuts.util.NBlankable;
import net.thevpc.nuts.util.NIllegalArgumentException;
import net.thevpc.nuts.util.NLiteral;
import net.thevpc.nuts.util.NOptional;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Base class for OpenAI-compatible cloud providers (Groq, Cerebras, OpenRouter,
 * GitHub Models, ...). Subclasses provide a name, a default base url, a model
 * list and static capabilities; the wire protocol and auth handling are
 * inherited.
 *
 * <p>The wire shape is protocol-aware (design doc §8): an instance resolves its
 * protocol id — its own {@code --protocol} param, else the type's
 * {@link #defaultProtocol()} — and the chat wire, base url, model-enumeration
 * path/parse and default caching mode are those of the matching wire class
 * ({@link NaruModelProtocolOpenAICompat}, {@link NaruModelProtocolAnthropicCompat}
 * or {@link NaruModelProtocolGeminiNative}). Providers whose shape is fixed
 * simply declare no other {@code --protocol}.
 */
public abstract class AbstractOpenAICompatProvider extends AbstractNaruModelProvider {
    /**
     * Live model enumeration cached per (type, protocol, url, key) — design §9:
     * several registrations of one type that share a key and endpoint cost one
     * listing, not one each, while a registration with its own key gets its own
     * entry, as does one speaking a different wire protocol.
     */
    private static final Map<String, ModelCacheEntry> LIVE_MODELS_CACHE = new ConcurrentHashMap<>();
    private static final long LIVE_MODELS_TTL_MS = 5 * 60 * 1000L;
    private static final long REACHABILITY_TTL_MS = 5000L;

    /**
     * Reachability results keyed by url: registrations pointing at the same
     * endpoint share one probe (design §11: probe caching is type/url scoped,
     * not instance scoped).
     */
    private static final Map<String, ProbeResult> REACHABILITY_CACHE = new ConcurrentHashMap<>();

    /** The last live-lookup error per session id ({@code ""} for a call outside any session). */
    private final Map<String, String> providerErrors = new ConcurrentHashMap<>();

    protected final Map<NaruModelConfig, NaruModelProtocol> protocols = new HashMap<>();

    protected AbstractOpenAICompatProvider(String name, String[] defaultEnvKeys) {
        super(name, defaultEnvKeys);
    }

    protected String chatPath() {
        return "chat/completions";
    }

    /**
     * Fallback base url when {@code <name>.url} config is not set. This is the
     * provider's own endpoint and belongs to its {@link #defaultProtocol()} wire;
     * protocol-aware resolution is {@link #resolvedBaseUrl(NaruModelContext, String)}.
     */
    protected abstract String baseUrl(NaruModelContext context);

    /**
     * Statically maps capabilities since cloud-hosted capabilities cannot be polled
     * natively. Capabilities may depend on the wire shape (native Gemini's
     * {@code CachedContent}-resource caching, ...) — when they do, resolve the wire
     * via {@link #resolvedProtocolId(NaruModelContext)} rather than taking it as a
     * parameter; providers that do not change under {@code --protocol} ignore it.
     */
    protected abstract NaruModelCapabilities resolveCapabilities(String modelName, NaruModelContext context);

    /**
     * The wire decision (design doc §8). The provider types that build on this
     * base all resolve here: a configured {@code --protocol} that the provider
     * declares is built as that wire shape; anything else — nothing configured,
     * the provider's own default id, or a wire the provider does not declare —
     * falls back to the provider's own default protocol. A non-default protocol
     * the provider cannot speak is <b>ignored with a warning</b>, never silently
     * substituted and never fatal: the default wire keeps working.
     */
    protected NaruModelProtocol createProtocol(NaruModelConfig model, NaruModelCapabilities capabilities, NaruModelContext context) {
        String pid = resolvedProtocolId(context);
        if (pid == null || pid.equalsIgnoreCase(defaultProtocol())) {
            return createDefaultProtocol(model, capabilities, context);
        }
        if (!supportsProtocolId(pid)) {
            NLog.of(getClass()).log(NMsg.ofC(
                    "provider '%s' does not support protocol '%s' (supported: %s) — ignored, using its default wire '%s'.",
                    name(), pid, String.join(", ", new TreeSet<>(supportedProtocols())), defaultProtocol()
            ).asWarning());
            return createDefaultProtocol(model, capabilities, context);
        }
        return createProtocolShape(model, capabilities, context, pid);
    }

    /**
     * Builds a declared, non-default wire shape: {@link NaruModelProtocolGeminiNative
     * native gemini}, {@link NaruModelProtocolAnthropicCompat anthropic}, or the
     * plain {@link NaruModelProtocolOpenAICompat OpenAI-compatible} shape (the
     * wire id itself is not inspected here beyond the two distinct shapes — the
     * openai id and any provider-declared id that maps onto the openai wire).
     */
    protected NaruModelProtocol createProtocolShape(NaruModelConfig model, NaruModelCapabilities capabilities, NaruModelContext context, String protocolId) {
        if (NaruModelProtocolGeminiNative.PROTOCOL_ID.equalsIgnoreCase(protocolId)) {
            return new NaruModelProtocolGeminiNative(this, model, name(), null,
                    capabilities, resolvedBaseUrl(context, protocolId), isLocal(context), defaultReadTimeout(context));
        }
        if (NaruModelProtocolAnthropicCompat.PROTOCOL_ID.equalsIgnoreCase(protocolId)) {
            return new NaruModelProtocolAnthropicCompat(this, model, name(), "v1/messages",
                    capabilities, resolvedBaseUrl(context, protocolId), isLocal(context), defaultReadTimeout(context));
        }
        return new NaruModelProtocolOpenAICompat(this, model, name(), resolvedChatPath(context),
                capabilities, resolvedBaseUrl(context, protocolId), isLocal(context), defaultReadTimeout(context),
                new NaruOpenAiRequestSerializer(thinkingWire(model, context),
                        requiresReasoningContent(model == null ? null : model.model())));
    }

    /**
     * The chat endpoint path of the openai-shaped wire: the instance's own
     * {@code chatPath} param, else the provider's {@link #chatPath()} hook.
     */
    protected String resolvedChatPath(NaruModelContext context) {
        return configValue("chatPath", context).orElse(chatPath());
    }

    /**
     * The provider's own default wire, used when no {@code --protocol} (or the
     * default one) is configured. Base: the plain OpenAI-compatible shape. A
     * provider with its own dialect — mistral's rate-limit headers, ollama's
     * native chat, openrouter's envelope — overrides this and returns its class.
     */
    protected NaruModelProtocol createDefaultProtocol(NaruModelConfig model, NaruModelCapabilities capabilities, NaruModelContext context) {
        return new NaruModelProtocolOpenAICompat(this, model, name(),
                configValue("chatPath", context).orElse(chatPath()),
                capabilities, resolvedBaseUrl(context, defaultProtocol()), isLocal(context), defaultReadTimeout(context),
                new NaruOpenAiRequestSerializer(thinkingWire(model, context),
                        requiresReasoningContent(model == null ? null : model.model())));
    }

    /**
     * The thinking wire this provider type speaks. The generic base is OpenAI's
     * {@code reasoning_effort}; a provider with a different dialect overrides
     * this, which is how OpenRouter's {@code reasoning} object and Qwen's
     * {@code enable_thinking} stay out of the generic serializer.
     */
    /**
     * Whether this provider requires previous assistant {@code reasoning_content}
     * to be replayed. DeepSeek and Kimi document a 400 when a tool-carrying request
     * drops it. OpenAI-family endpoints do not; sending an unknown message field to
     * them is avoided.
     */
    protected boolean requiresReasoningContent(String model) {
        String type = type() == null ? "" : type().toLowerCase(java.util.Locale.ROOT);
        return type.equals("deepseek") || type.equals("kimi")
                || (type.equals("nvidia") && model != null && model.toLowerCase(java.util.Locale.ROOT).contains("deepseek"));
    }

    protected NaruThinkingWire thinkingWire(NaruModelConfig model, NaruModelContext context) {
        NaruThinkingCapability declared = declaredThinkingCapability(context).orNull();
        String wire = declared == null ? null : declared.wire();
        if (wire == null) {
            String protocol = configValue("protocol", context).orNull();
            NaruThinkingPresets.Match preset = "custom".equalsIgnoreCase(type()) && protocol != null
                    ? NaruThinkingPresets.forModel(protocol, model == null ? null : model.model())
                    : NaruThinkingPresets.forModel(type(), model == null ? null : model.model());
            if (preset == null && protocol != null) {
                preset = NaruThinkingPresets.forModel(protocol,
                        model == null ? null : model.model());
            }
            // "none" in the table means "no verified adapter"; an explicit
            // --thinking=levels on such a provider must still use the generic
            // OpenAI wire rather than silently sending nothing.
            if (preset != null && !"none".equalsIgnoreCase(preset.wire())) {
                wire = preset.wire();
            }
        }
        return wire == null ? NaruOpenAiThinkingWire.INSTANCE : NaruThinkingWireRegistry.of(wire);
    }

    /**
     * Whether the provider declares {@code protocolId} among the wires it can
     * build ({@link #supportedProtocols()}). The type's own default is always
     * implied, so it is not re-declared.
     */
    protected boolean supportsProtocolId(String protocolId) {
        Set<String> supported = supportedProtocols();
        if (supported == null) {
            return false;
        }
        if (protocolId != null && protocolId.equalsIgnoreCase(defaultProtocol())) {
            return true;
        }
        for (String s : supported) {
            if (s.equalsIgnoreCase(protocolId)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The instance's wire protocol id: its own {@code --protocol} param
     * (registration or the {@code <id>.protocol} env key), case-normalised, else
     * the type's {@link #defaultProtocol()}.
     */
    protected String resolvedProtocolId(NaruModelContext context) {
        NOptional<String> protocol = configValue("protocol", context);
        if (protocol.isPresent() && !NBlankable.isBlank(protocol.get())) {
            return protocol.get().trim().toLowerCase();
        }
        return defaultProtocol();
    }

    /**
     * The base url the given wire shape talks to: the instance's own {@code url}
     * first (§6), then the wire class's own default base url (native gemini
     * points at Google itself), then the provider's {@link #baseUrl(NaruModelContext)}
     * (assumed to speak the type's default wire).
     */
    protected String resolvedBaseUrl(NaruModelContext context, String protocolId) {
        String own = configValue("url", context).orNull();
        if (!NBlankable.isBlank(own)) {
            return own.replaceAll("/+$", "");
        }
        if (NaruModelProtocolGeminiNative.PROTOCOL_ID.equalsIgnoreCase(protocolId)) {
            return NaruModelProtocolGeminiNative.DEFAULT_BASE_URL;
        }
        return baseUrl(context);
    }

    /**
     * The protocol-aware {@code /models} listing path. For the anthropic and
     * native-gemini wires the wire class's own path wins; for the openai wire —
     * the type's default or an explicit override — the provider's
     * {@link #modelsPath()} hook wins because the provider knows its own
     * endpoint layout.
     */
    protected String resolvedModelsPath(NaruModelContext context, String protocolId) {
        if (!NaruModelProtocolAnthropicCompat.PROTOCOL_ID.equalsIgnoreCase(protocolId)
                && !NaruModelProtocolGeminiNative.PROTOCOL_ID.equalsIgnoreCase(protocolId)) {
            return modelsPath();
        }
        if (NaruModelProtocolAnthropicCompat.PROTOCOL_ID.equalsIgnoreCase(protocolId)) {
            return NaruModelProtocolAnthropicCompat.modelsPath();
        }
        return NaruModelProtocolGeminiNative.modelsPath();
    }

    @Override
    public NOptional<NaruEmbeddingProtocol> getEmbeddingProtocol(NaruModelConfig model, NaruModelContext context) {
        if (!model.provider().equals(name())) {
            return NOptional.ofNamedEmpty(NMsg.ofC("embeddings for %s", model));
        }
        String pid = resolvedProtocolId(context);
        if (NaruModelProtocolAnthropicCompat.PROTOCOL_ID.equalsIgnoreCase(pid)
                || NaruModelProtocolGeminiNative.PROTOCOL_ID.equalsIgnoreCase(pid)) {
            return NOptional.ofNamedEmpty(NMsg.ofC("embeddings for %s", model));
        }
        return NOptional.of(new NaruOpenAiEmbeddingProtocol(this, model, resolvedBaseUrl(context, pid)));
    }

    @Override
    public NOptional<NaruModelProtocol> getProtocol(NaruModelConfig model, NaruModelContext context) {
        if (!model.provider().equals(name())) {
            return NOptional.ofNamedEmpty(NMsg.ofC("protocol for %s", model));
        }
        NaruModelCapabilities capabilities = applyCapabilityOverrides(
                resolveCapabilities(model.model(), context), model.model(), context);
        return NOptional.of(protocols.computeIfAbsent(model,
                k -> createProtocol(model, capabilities, context)));
    }

    /**
     * Lets an explicit registration/environment value beat what the provider
     * inferred about a model's capabilities. Catalogue claims are optimistic --
     * a provider advertises that an endpoint accepts a parameter, not that a
     * model reliably honours it -- and the person who tried the model is the
     * one who knows. {@code <id>.tools=false} (or {@code /model add … --tools=false})
     * switches the model to tool-call emulation, which is what fixes an
     * over-eager catalogue for a model that writes its calls as text. The
     * generic {@code custom} type already read this key; the override makes the
     * same knob work on every OpenAI-compatible cloud provider.
     */
    protected NaruModelCapabilities applyCapabilityOverrides(NaruModelCapabilities capabilities,
                                                             String modelName,
                                                             NaruModelContext context) {
        if (capabilities == null) {
            return null;
        }
        Boolean tools = configValue("tools", context)
                .flatMap(x -> NLiteral.of(x).asBoolean()).orNull();
        NaruThinkingCapability declared = declaredThinkingCapability(context).orNull();
        NaruThinkingCapability thinking = declared;
        if (thinking == null && "ollama".equalsIgnoreCase(type())) {
            // Ollama's /api/show reports the exact values the model accepts, which
            // is more precise than any preset. UNKNOWN means the probe did not
            // succeed; otherwise a reported no-thinking/richer shape wins, while
            // a plain legacy toggle keeps a richer preset (gpt-oss ladder).
            NaruThinkingCapability detected = capabilities.thinkingCapability();
            if (capabilities != NaruModelCapabilitiesImpl.UNKNOWN) {
                boolean richerDetected = detected.depthKind() == NaruThinkingCapability.DepthKind.LADDER
                        || detected.depthKind() == NaruThinkingCapability.DepthKind.BUDGET;
                boolean reportedNone = !detected.isThinking();
                if (richerDetected || reportedNone) {
                    thinking = detected;
                }
            }
        }
        if (thinking == null && "llamacpp".equalsIgnoreCase(type())) {
            // llama.cpp's /props reports chat_template_caps.reasoning_effort_levels
            // on recent builds; that probed shape is more precise than the
            // generic template-toggle preset, while an absent probe keeps it.
            NaruThinkingCapability detected = capabilities.thinkingCapability();
            if (detected.isThinking()) {
                thinking = detected;
            }
        }
        if (thinking == null) {
            String protocol = configValue("protocol", context).orNull();
            NaruThinkingPresets.Match preset = "custom".equalsIgnoreCase(type()) && protocol != null
                    ? NaruThinkingPresets.forModel(protocol, modelName)
                    : NaruThinkingPresets.forModel(type(), modelName);
            if (preset == null && protocol != null) {
                preset = NaruThinkingPresets.forModel(protocol, modelName);
            }
            if (preset != null) {
                thinking = preset.capability().withWire(preset.wire());
            }
        }
        if (thinking == null) {
            thinking = capabilities.thinkingCapability();
        }
        if (thinking.thinkingKind() == NaruThinkingCapability.ThinkingKind.NONE
                && thinking.depthKind() == NaruThinkingCapability.DepthKind.NONE
                && thinking.reasoning() == NaruThinkingCapability.Reasoning.NEVER
                && capabilities.isThinking()) {
            // A provider inference says the model reasons but the preset table
            // says there is no control: keep the reasoning fact, not just the
            // control fact. DeepSeek-R1/Colibri are the cases.
            thinking = NaruThinkingCapability.builder()
                    .reasoning(NaruThinkingCapability.Reasoning.ALWAYS)
                    .thinksByDefault(true)
                    .canDisable(false)
                    .exposure(thinking.exposure())
                    .build();
        }
        // "The model thinks" and "the model's thinking can be controlled" are
        // different facts. An explicit `--thinking=none` says the model does not
        // think; an unverified preset says it may think but NARU sends no control,
        // so the existing capability must keep its say (DeepSeek-R1 is the case).
        boolean thinks = declared != null ? declared.isThinking() : capabilities.isThinking();
        boolean sameTools = tools == null || tools == capabilities.isTools();
        if (sameTools && thinking.equals(capabilities.thinkingCapability())
                && thinks == capabilities.isThinking()) {
            return capabilities;
        }
        boolean effectiveTools = tools == null ? capabilities.isTools() : tools;
        return new NaruModelCapabilitiesImpl(
                capabilities.isVision(), effectiveTools, thinks,
                capabilities.isEmbedding(),
                capabilities.contextLength(), capabilities.cachingMode(), capabilities.isStreaming(),
                capabilities.isFree(), capabilities.isLocal(), thinking);
    }

    public boolean isApiKeySet(NaruModelContext context){
        String apiKey = apiKey(context).orNull();
        if (NBlankable.isBlank(apiKey)) {
            return false;
        }
        return true;
    }

    /**
     * Whether the endpoint was explicitly pointed somewhere ({@code url} param).
     * An explicit endpoint — a local vLLM, llama.cpp, Ollama or a private gateway —
     * often needs no API key; the "API key not set" guard belongs to the cloud
     * provider defaults, not to a self-hosted endpoint the caller chose.
     */
    protected boolean hasExplicitEndpoint(NaruModelContext context) {
        return !NBlankable.isBlank(configValue("url", context).orNull());
    }

    protected boolean canListModels(NaruModelContext context) {
        return isApiKeySet(context) || hasExplicitEndpoint(context);
    }

    @Override
    public List<String> findModelIds(NaruModelContext context) {
        if (!canListModels(context)) {
            return Collections.emptyList();
        }
        return findModelIdsWithLiveFallback(context, new ArrayList<>());
    }

    protected NDuration connectTimeout(NaruModelContext context) {
        return configValue("connectTimeout", context).flatMap(x -> NDuration.of(x))
                .orElseGetOptionalFrom(() -> configValue("timeout", context).flatMap(x -> NDuration.of(x)))
                .orElse(NDuration.ofSeconds(120));
    }

    protected NDuration readTimeout(NaruModelContext context) {
        return configValue("readTimeout", context).flatMap(x -> NDuration.of(x))
                .orElseGetOptionalFrom(() -> configValue("timeout", context).flatMap(x -> NDuration.of(x)))
                .orElse(defaultReadTimeout(context));
    }

    /**
     * Locality for an OpenAI-compatible provider: the endpoint it talks to is
     * local when its resolved base url is ({@code localhost}, {@code 127.0.0.1},
     * {@code [::1]}). A cloud provider's default base url is remote; a custom
     * endpoint registration pointing at a local server is local.
     */
    @Override
    protected boolean defaultLocal(NaruModelContext context) {
        return NaruModelTimeouts.isLocalUrl(resolvedBaseUrl(context, resolvedProtocolId(context)));
    }


    protected String modelsPath() {
        return "models";
    }

    private void storeError(NaruModelContext context, String errorMsg) {
        if (context != null) {
            providerErrors.put(errorKey(context), errorMsg);
        }
    }

    private void clearError(NaruModelContext context) {
        if (context != null) {
            providerErrors.remove(errorKey(context));
        }
    }

    /** Returns the last live-model lookup error recorded for this session, if any. */
    public String getError(NaruModelContext context) {
        return context == null ? null : providerErrors.get(errorKey(context));
    }

    private static String errorKey(NaruModelContext context) {
        return context.sessionId() == null ? "" : context.sessionId();
    }

    /**
     * Why this provider lists nothing right now, phrased for a user. An explicit key failure or a
     * failed live lookup wins; otherwise a provider with no key says so, which is the difference
     * between "openai is missing" and "openai needs OPENAI_API_KEY".
     */
    @Override
    public String statusMessage(NaruModelContext context) {
        String recorded = getError(context);
        if (recorded != null && !recorded.isBlank()) {
            return recorded;
        }
        // Only a provider that declares env keys has a key to be missing (ollama declares none),
        // so the keyless case is named rather than assumed and a local server is never told it
        // needs an API key.
        String[] declared = defaultEnvKey();
        if (declared != null && declared.length > 0 && !isApiKeySet(context) && !hasExplicitEndpoint(context)) {
            return "API key not set";
        }
        return null;
    }

    protected List<String> fetchLiveModelIds(NaruModelContext context) {
        String apiKey = apiKey(context).orNull();
        boolean anonymous = NBlankable.isBlank(apiKey);
        if (anonymous && !hasExplicitEndpoint(context)) {
            storeError(context, "API key not set");
            return Collections.emptyList();
        }
        clearError(context);
        String protocolId = resolvedProtocolId(context);
        if (!supportsProtocolId(protocolId)) {
            // the chat wire falls back to the provider's default when the requested
            // protocol is unsupported — enumerate against that same wire
            protocolId = defaultProtocol();
        }
        String path = resolvedModelsPath(context, protocolId);
        if (NBlankable.isBlank(path)) {
            storeError(context, "Models path not configured");
            return Collections.emptyList();
        }
        // the listing is a wire-level GET: auth header and parse shape belong to
        // the wire class, not to the provider (openai: Bearer + data[].id;
        // anthropic: x-api-key; native gemini: x-goog-api-key + models[].name)
        String authHeaderName = null;
        String authHeaderValue = null;
        Function<NElement, List<String>> idParser;
        if (NaruModelProtocolAnthropicCompat.PROTOCOL_ID.equalsIgnoreCase(protocolId)) {
            authHeaderName = NaruModelProtocolAnthropicCompat.authHeaderName();
            authHeaderValue = NaruModelProtocolAnthropicCompat.authHeaderValue(apiKey);
            idParser = NaruModelProtocolOpenAICompat::parseModelIds;
        } else if (NaruModelProtocolGeminiNative.PROTOCOL_ID.equalsIgnoreCase(protocolId)) {
            authHeaderName = NaruModelProtocolGeminiNative.authHeaderName();
            authHeaderValue = NaruModelProtocolGeminiNative.authHeaderValue(apiKey);
            idParser = NaruModelProtocolGeminiNative::parseModelIds;
        } else {
            authHeaderName = NaruModelProtocolOpenAICompat.authHeaderName();
            authHeaderValue = NaruModelProtocolOpenAICompat.authHeaderValue(apiKey);
            idParser = NaruModelProtocolOpenAICompat::parseModelIds;
        }
        try {
            NHttpClient http = NHttpClient.of()
                    .connectTimeout(NDuration.ofSeconds(10))
                    .baseUri(resolvedBaseUrl(context, protocolId));

            NHttpRequest request = http.GET(path)
                    .timeout(NDuration.ofSeconds(10));
            if (!anonymous && !NBlankable.isBlank(authHeaderValue)) {
                request.header(authHeaderName, authHeaderValue);
            }

            NHttpResponse response = request.run();
            if (response.isError()) {
                NHttpCode nHttpCode = response.statusCode();
                switch (nHttpCode.code()){
                    case 403:
                    case 429:
                        storeError(context, "Insufficient balance or rate limited (HTTP " + nHttpCode + ")");
                        break;
                    default:
                        storeError(context, "Failed to fetch live models: HTTP " + nHttpCode + " " + response.statusMessage());
                        NLog.of(getClass()).log(NMsg.ofC(
                                "Failed to fetch live models from %s: HTTP %s %s",
                                name(), nHttpCode, response.statusMessage()
                        ).asFineAlert());
                }
                return Collections.emptyList();
            }

            NElement root = NElementReader.ofJson().read(response.contentAsString());
            return idParser.apply(root);
        } catch (Exception e) {
            storeError(context, "Error fetching live models: " + e.getMessage());
            NLog.of(getClass()).log(NMsg.ofC(
                    "Error fetching live models from %s: %s", name(), e.getMessage()
            ).asFineAlert());
            return Collections.emptyList();
        }
    }

    protected List<String> findModelIdsWithLiveFallback(NaruModelContext context, List<String> staticFallback) {
        if (!canListModels(context)) {
            return Collections.emptyList();
        }
        long now = System.currentTimeMillis();
        String protocolId = resolvedProtocolId(context);
        String cacheKey = type() + "|" + protocolId + "|"
                + resolvedBaseUrl(context, protocolId) + "|" + apiKey(context).orNull();
        ModelCacheEntry cached = LIVE_MODELS_CACHE.get(cacheKey);
        if (cached != null && (now - cached.at) < LIVE_MODELS_TTL_MS) {
            return cached.ids;
        }
        List<String> live = fetchLiveModelIds(context);
        if (!live.isEmpty()) {
            LIVE_MODELS_CACHE.put(cacheKey, new ModelCacheEntry(live, now));
            return live;
        }
        return staticFallback;
    }

    // ── Reachability probe ─────────────────────────────────────────────────────

    /**
     * Short-timeout liveness probe on the given url with a small TTL cache.
     * Any HTTP response (even 4xx/5xx) means the endpoint is reachable;
     * connection failures/timeouts mean it is not.
     */
    protected boolean isReachable(String url) {
        long now = System.currentTimeMillis();
        ProbeResult cached = REACHABILITY_CACHE.get(url);
        if (cached != null && (now - cached.at) < REACHABILITY_TTL_MS) {
            return cached.ok;
        }
        boolean ok = probeUrl(url);
        REACHABILITY_CACHE.put(url, new ProbeResult(ok, now));
        return ok;
    }

    private boolean probeUrl(String url) {
        try {
            NHttpClient http = NHttpClient.of()
                    .connectTimeout(NDuration.ofSeconds(3))
                    .baseUri(url);
            http.GET("/").timeout(NDuration.ofSeconds(3)).run();
            return true; // any response = reachable
        } catch (Exception e) {
            return false;
        }
    }

    private static class ProbeResult {
        final boolean ok;
        final long at;

        ProbeResult(boolean ok, long at) {
            this.ok = ok;
            this.at = at;
        }
    }

    private static class ModelCacheEntry {
        final List<String> ids;
        final long at;

        ModelCacheEntry(List<String> ids, long at) {
            this.ids = ids;
            this.at = at;
        }
    }
}
