package net.thevpc.naru.ext.models.qwen;

import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruCachingMode;
import net.thevpc.naru.api.model.NaruModelCapabilities;
import net.thevpc.naru.ext.models.NaruModelCapabilitiesImpl;
import net.thevpc.naru.ext.models.openai.AbstractOpenAICompatProvider;
import net.thevpc.naru.ext.models.thinking.NaruQwenThinkingWire;
import net.thevpc.naru.ext.models.thinking.NaruThinkingWire;

import java.util.Set;

/**
 * Qwen provider — OpenAI-compatible format for Alibaba Cloud's Qwen models.
 * <p>
 * Endpoint: POST {baseUrl}/chat/completions
 * <p>Default baseUrl: https://dashscope.aliyuncs.com/compatible-mode/v1
 * <p>API key lookup: {@code DASHSCOPE_API_KEY}
 */
public class NaruQwenProvider extends AbstractOpenAICompatProvider {
    private static final Set<String> SUPPORTED_PROTOCOLS = Set.of(
            "openai"
    );

    // Fallback models list — live /models listing is authoritative when API key is set.
    private static final java.util.List<String> FALLBACK_MODELS = java.util.List.of(
            "qwen-turbo",
            "qwen-plus",
            "qwen-max",
            "qwen-max-longcontext",
            "qwen-vl-plus",
            "qwen-vl-max"
    );

    public NaruQwenProvider() {
        super("qwen", new String[]{"DASHSCOPE_API_KEY"});
    }

    @Override
    protected String baseUrl(NaruModelContext context) {
        return "https://dashscope.aliyuncs.com/compatible-mode/v1";
    }

    @Override
    public Set<String> supportedProtocols() {
        return SUPPORTED_PROTOCOLS;
    }

    @Override
    protected NaruThinkingWire thinkingWire(net.thevpc.naru.api.model.NaruModelConfig model,
                                            NaruModelContext context) {
        return NaruQwenThinkingWire.INSTANCE;
    }

    @Override
    protected NaruModelCapabilities resolveCapabilities(String modelName, NaruModelContext context) {
        // Qwen models: vision for vl variants, tools, thinking (some models?), embedding (not currently)
        boolean vision = modelName.contains("vl"); // Qwen-VL series support vision
        boolean tools = true;
        boolean thinking = modelName.contains("plus") || modelName.contains("max") || modelName.contains("turbo"); // heuristic
        boolean embedding = false;
        long contextLength = 131072L; // 128K for the current commercial Qwen lines
        if (modelName.contains("longcontext")) {
            contextLength = 1048576L; // 1M for the long-context DashScope line
        } else if (modelName.contains("turbo")) {
            contextLength = 1048576L; // qwen-turbo is the 1M-context tier
        }
        return new NaruModelCapabilitiesImpl(vision, tools, thinking, embedding, contextLength,
                NaruCachingMode.AUTOMATIC_PREFIX);
    }

    @Override
    public java.util.List<String> findModelIds(NaruModelContext context) {
        return findModelIdsWithLiveFallback(context, FALLBACK_MODELS);
    }
}
