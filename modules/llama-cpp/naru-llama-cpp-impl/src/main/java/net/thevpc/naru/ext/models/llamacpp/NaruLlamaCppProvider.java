package net.thevpc.naru.ext.models.llamacpp;

import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.model.NaruCachingMode;
import net.thevpc.naru.api.model.NaruModelCapabilities;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelKey;
import net.thevpc.naru.api.model.NaruModelInfo;
import net.thevpc.naru.api.model.NaruModelParamDeclaration;
import net.thevpc.naru.api.model.NaruModelProtocol;
import net.thevpc.naru.api.model.NaruRegistrationFields;
import net.thevpc.naru.api.model.NaruModelPsResult;
import net.thevpc.naru.api.model.NaruThinkingCapability;
import net.thevpc.naru.ext.models.NaruModelCapabilitiesImpl;
import net.thevpc.naru.ext.models.openai.AbstractOpenAICompatProvider;
import net.thevpc.naru.ext.models.openai.NaruModelProtocolOpenAICompat;
import net.thevpc.naru.ext.models.openai.NaruOpenAiRequestSerializer;
import net.thevpc.naru.ext.models.thinking.NaruChatTemplateEnableThinkingWire;
import net.thevpc.naru.ext.models.thinking.NaruChatTemplateReasoningEffortWire;
import net.thevpc.naru.ext.models.thinking.NaruThinkingWire;
import net.thevpc.naru.ext.models.thinking.NaruThinkingWireRegistry;
import net.thevpc.naru.ext.tools.llamacpp.LlamaCppPaths;
import net.thevpc.naru.ext.tools.llamacpp.LlamaCppService;
import net.thevpc.nuts.elem.NArrayElement;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.net.NHttpClient;
import net.thevpc.nuts.net.NHttpRequest;
import net.thevpc.nuts.net.NHttpResponse;
import net.thevpc.nuts.time.NDuration;
import net.thevpc.nuts.util.NBlankable;
import net.thevpc.nuts.util.NLiteral;
import net.thevpc.nuts.util.NOptional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Chat provider for a local {@code llama-server} process.
 *
 * <p>llama.cpp exposes the OpenAI-compatible API under {@code /v1}, so this
 * provider is an {@link AbstractOpenAICompatProvider} whose base URL is the
 * server root ({@code llamacpp.url}, default {@code http://127.0.0.1:8080}) and
 * whose chat path is {@code v1/chat/completions}. The path is chosen to agree
 * with the resolved base URL: a URL that already ends in {@code /v1} keeps the
 * plain {@code chat/completions} path, so both conventions work.
 *
 * <p>There is no API key. A model is any local GGUF: the model ids come from the
 * models directory (and, when the server is up, from its live {@code /v1/models}).
 * Installing a model provisions its GGUF file(s); uninstalling deletes them.
 */
public class NaruLlamaCppProvider extends AbstractOpenAICompatProvider {

    private final java.util.Map<String, net.thevpc.naru.ext.tools.llamacpp.LlamaCppModelInfo> localModels = new java.util.HashMap<>();
    private final Map<String, NaruModelCapabilities> cachedCapabilities = new ConcurrentHashMap<>();

    public NaruLlamaCppProvider() {
        super("llamacpp", new String[0]);
    }


    /**
     * llama.cpp's own registration knobs. The core vocabulary owns endpoint/timeout/sampling
     * fields; these are the knobs specific to the local server lifecycle and are declared here
     * rather than inferred from their names in the store or the desktop form.
     */
    @Override
    public List<NaruModelParamDeclaration> paramDeclarations() {
        return List.of(
                NaruModelParamDeclaration.of("bin", "Server binary",
                                "Path to the llama-server executable (defaults to the managed binary under llamacpp.home)",
                                NaruRegistrationFields.Kind.TEXT)
                        .withAliases("binary"),
                NaruModelParamDeclaration.of("tmp", "Temporary directory",
                                "Scratch directory used for llama.cpp downloads and staging files",
                                NaruRegistrationFields.Kind.TEXT)
                        .withAliases("tmpDir"),
                NaruModelParamDeclaration.of("chatPath", "Chat path",
                                "Override the OpenAI-compatible chat path (default v1/chat/completions)",
                                NaruRegistrationFields.Kind.TEXT),
                NaruModelParamDeclaration.of("probe", "Probe endpoint",
                                "Check the server before listing models",
                                NaruRegistrationFields.Kind.BOOL)
                        .withSuggestedValues("true", "false"),
                NaruModelParamDeclaration.of("tools", "Native tool calls",
                                "Advertise and accept native tool calls on this endpoint",
                                NaruRegistrationFields.Kind.BOOL)
                        .withSuggestedValues("true", "false"));
    }

    @Override
    protected String baseUrl(NaruModelContext context) {
        return LlamaCppPaths.url(context);
    }

    @Override
    protected NaruModelCapabilities resolveCapabilities(String modelName, NaruModelContext context) {
        String cacheKey = cacheKey(modelName, context);
        NaruModelCapabilities cached = cachedCapabilities.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        long contextLength = configValue("contextLength", context)
                .flatMap(x -> NLiteral.of(x).asLong()).orElse(32768L);
        NaruThinkingCapability detected = probeThinkingCapability(modelName, context).orNull();
        // llama.cpp does automatic prefix caching natively
        NaruModelCapabilities capabilities = detected == null
                ? new NaruModelCapabilitiesImpl(false, true, false, false, contextLength,
                        NaruCachingMode.AUTOMATIC_PREFIX, true, true, true)
                : new NaruModelCapabilitiesImpl(false, true, detected.isThinking(), false, contextLength,
                        NaruCachingMode.AUTOMATIC_PREFIX, true, true, true, detected);
        cachedCapabilities.put(cacheKey, capabilities);
        return capabilities;
    }

    @Override
    public NOptional<NaruModelCapabilities> cachedCapabilities(String model, NaruModelContext context) {
        NaruModelCapabilities c = model == null ? null : cachedCapabilities.get(cacheKey(model, context));
        return c == null ? NOptional.ofNamedEmpty("cached capabilities for " + model)
                : NOptional.of(c);
    }

    private String cacheKey(String model, NaruModelContext context) {
        return resolvedBaseUrl(context, defaultProtocol()) + "\n" + model;
    }

    /**
     * Ask llama.cpp's {@code /props} for the loaded model's chat template and its
     * reported {@code chat_template_caps}. Recent builds report
     * {@code reasoning_effort_levels} and {@code supports_reasoning_effort}, which
     * document the exact effort names the template renders distinctly; the probe
     * also includes the template text, where {@code enable_thinking} indicates the
     * documented boolean kwarg. Both are best-effort: an older server, a sleeping
     * model or an unreachable endpoint leaves the preset in charge.
     */
    private NOptional<NaruThinkingCapability> probeThinkingCapability(String model, NaruModelContext context) {
        try {
            NHttpClient http = NHttpClient.of()
                    .connectTimeout(NDuration.ofSeconds(2))
                    .baseUri(resolvedBaseUrl(context, defaultProtocol()));
            NHttpRequest request = http.GET("props")
                    .timeout(NDuration.ofSeconds(2))
                    .parameter("model", model)
                    .parameter("autoload", "false");
            NHttpResponse response = request.run();
            if (response.statusCode() == null || !response.statusCode().isOk()) {
                return NOptional.ofNamedEmpty("props");
            }
            NElement root = NElementReader.ofJson().read(response.contentAsString());
            NaruThinkingCapability capability = parsePropsThinking(root);
            return capability == null ? NOptional.ofNamedEmpty("props") : NOptional.of(capability);
        } catch (Exception e) {
            return NOptional.ofNamedEmpty("props");
        }
    }

    /**
     * Capability declared by llama.cpp {@code /props}, or null when this build
     * does not report anything richer than the generic preset. Package-visible
     * for tests.
     */
    static NaruThinkingCapability parsePropsThinking(NElement root) {
        if (root == null || !root.isAnyObject()) {
            return null;
        }
        NObjectElement props = root.asObject().get();
        NObjectElement caps = props.getObject("chat_template_caps").orNull();
        List<String> levels = new ArrayList<>();
        if (caps != null) {
            NArrayElement arr = caps.getArray("reasoning_effort_levels").orNull();
            if (arr != null) {
                for (NElement el : arr.children()) {
                    String level = el.asStringValue().orNull();
                    if (!NBlankable.isBlank(level)) {
                        String trimmed = level.trim();
                        if (!levels.contains(trimmed)) {
                            levels.add(trimmed);
                        }
                    }
                }
            }
        }
        if (!levels.isEmpty()) {
            return NaruThinkingCapability.builder()
                    .reasoning(NaruThinkingCapability.Reasoning.OPTIONAL)
                    .thinksByDefault(false)
                    .canDisable(true)
                    .thinking(NaruThinkingCapability.ThinkingKind.TOGGLE)
                    .ladder(null, levels.toArray(new String[0]))
                    .exposure(NaruThinkingCapability.Exposure.NATIVE)
                    .wire("chat-template-reasoning-effort")
                    .build();
        }
        String template = props.getStringValue("chat_template").orNull();
        if (template != null && template.contains("enable_thinking")) {
            return NaruThinkingCapability.builder()
                    .reasoning(NaruThinkingCapability.Reasoning.OPTIONAL)
                    .thinksByDefault(false)
                    .canDisable(true)
                    .thinking(NaruThinkingCapability.ThinkingKind.TOGGLE)
                    .exposure(NaruThinkingCapability.Exposure.NATIVE)
                    .wire("chat-template-enable-thinking")
                    .build();
        }
        return null;
    }

    @Override
    protected NaruThinkingWire thinkingWire(NaruModelConfig model, NaruModelContext context) {
        NaruThinkingCapability declared = declaredThinkingCapability(context).orNull();
        if (declared != null) {
            if (declared.wire() != null) {
                return NaruThinkingWireRegistry.of(declared.wire());
            }
            if (declared.depthKind() == NaruThinkingCapability.DepthKind.LADDER) {
                return NaruChatTemplateReasoningEffortWire.INSTANCE;
            }
            if (declared.isThinking()) {
                return NaruChatTemplateEnableThinkingWire.INSTANCE;
            }
        }
        NaruModelCapabilities cached = model == null ? null
                : cachedCapabilities.get(cacheKey(model.model(), context));
        NaruThinkingCapability detected = cached == null ? null : cached.thinkingCapability();
        if (detected != null && detected.isThinking() && detected.wire() != null) {
            return NaruThinkingWireRegistry.of(detected.wire());
        }
        return super.thinkingWire(model, context);
    }

    @Override
    protected NaruModelProtocol createDefaultProtocol(NaruModelConfig model, NaruModelCapabilities capabilities, NaruModelContext context) {
        return new LlamaCppProtocol(this, model, name(),
                resolvedChatPathFor(context), capabilities, resolvedBaseUrl(context, defaultProtocol()),
                isLocal(context), defaultReadTimeout(context),
                new NaruOpenAiRequestSerializer(thinkingWire(model, context), false));
    }

    /** OpenAI-compatible wire with llama.cpp's selected thinking serializer. */
    static class LlamaCppProtocol extends NaruModelProtocolOpenAICompat {
        LlamaCppProtocol(NaruLlamaCppProvider provider, NaruModelConfig model, String configPrefix,
                         String chatPath, NaruModelCapabilities capabilities, String defaultBaseUrl,
                         boolean local, NDuration defaultReadTimeout,
                         NaruOpenAiRequestSerializer serializer) {
            super(provider, model, configPrefix, chatPath, capabilities, defaultBaseUrl,
                    local, defaultReadTimeout, serializer);
        }
    }

    /**
     * The OpenAI-compatible chat path, adjusted so it never doubles a {@code /v1}
     * that the configured base URL already carries.
     */
    private String resolvedChatPathFor(NaruModelContext context) {
        String explicit = configValue("chatPath", context).orNull();
        if (!NBlankable.isBlank(explicit)) {
            return explicit.trim();
        }
        String base = resolvedBaseUrl(context, defaultProtocol());
        if (base != null && base.matches(".*/v\\d+$")) {
            return "chat/completions";
        }
        return "v1/chat/completions";
    }

    @Override
    public boolean isAvailable(NaruModelContext context) {
        return LlamaCppService.of().isRunning(context);
    }

    @Override
    public String statusMessage(NaruModelContext context) {
        if (!LlamaCppService.of().isRunning(context)) {
            return "server not running";
        }
        return null;
    }

    @Override
    public List<String> findModelIds(NaruModelContext context) {
        LlamaCppService service = LlamaCppService.of();
        LinkedHashSet<String> ids = new LinkedHashSet<>(service.modelIds(context));
        localModels.clear();
        for (var info : service.listModels(context)) localModels.put(info.getId(), info);
        if (service.isRunning(context)) {
            for (NaruModelPsResult r : service.listPs(context)) {
                ids.add(r.getModel().model());
            }
        }
        return new ArrayList<>(ids);
    }

    @Override
    public NaruModelInfo getModelInfo(String model, NaruModelCapabilities capabilities, NaruModelContext context) {
        var local = localModels.get(model);
        if (local != null) {
                java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(
                        "(?i)(?:^|[-_.])((?:IQ|Q)[0-9]+_[A-Z0-9_]+|TQ[0-9]+_[A-Z0-9_]+|F16|BF16|F32)(?:[-_.]|$)")
                        .matcher(local.getFileName());
                String quant = matcher.find() ? matcher.group(1).toUpperCase(java.util.Locale.ROOT) : null;
                return new NaruModelInfo(name(), model, capabilities, quant,
                        local.getSizeBytes(), null, "GGUF");
        }
        return new NaruModelInfo(name(), model, capabilities);
    }

    @Override
    public boolean isSupportedInstallModel() {
        return true;
    }

    @Override
    public void installModel(NaruModelKey key, NaruSession session) {
        LlamaCppService.of().pullModel(key.model(), session, null);
    }

    @Override
    public boolean isSupportedUninstallModel() {
        return true;
    }

    @Override
    public void uninstallModel(NaruModelKey key, NaruSession session) {
        LlamaCppService.of().rmModel(key.model(), session, null);
    }

    @Override
    public boolean isSupportedPsModel() {
        return true;
    }

    @Override
    public List<NaruModelPsResult> psModel(NaruSession session) {
        return LlamaCppService.of().listPs(session);
    }
}
