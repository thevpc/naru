package net.thevpc.naru.ext.models.ollama;

import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruModelCapabilities;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelRequest;
import net.thevpc.naru.api.model.NaruModelProvider;
import net.thevpc.naru.api.model.NaruResponse;
import net.thevpc.naru.api.model.NaruStreamHandler;
import net.thevpc.naru.api.model.NaruThinkingConfig;
import net.thevpc.naru.api.model.NaruThinkingRequest;
import net.thevpc.naru.api.model.NaruThinkingResolution;
import net.thevpc.naru.api.model.NaruThinkingTuning;
import net.thevpc.naru.ext.models.NaruModelProtocolBase;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.time.NDuration;

import java.util.Map;

public class NaruModelProtocolOllamaNative extends NaruModelProtocolBase {

    /** The {@code --protocol=<wire>} id of this provider-native wire (design §8). */
    public static final String PROTOCOL_ID = "ollama";

    /**
     * Request env key carrying the {@code think} flag sent to Ollama.
     *
     * <p>Reading the request's {@code think} field is the only way to get reasoning
     * out of a reasoning model: Ollama returns no {@code message.thinking} at all
     * unless the request asks for it. Sending it unasked, on the other hand, is
     * worse than useless -- Ollama rejects a model that does not support thinking,
     * so a default of {@code true} would break every non-reasoning model.
     */
    public static final String THINK_ENV = "ollama.think";

    /**
     * Marker that the value in {@link #THINK_ENV} is a level name the model
     * advertised, not an arbitrary string. Without it the serializer only accepts
     * the common level vocabulary, which keeps a stray {@code think:"maybe"} from
     * being sent as a magic word.
     */
    public static final String THINK_LEVEL_ENV = "ollama.think.level";

    public NaruModelProtocolOllamaNative(NaruModelProvider provider, NaruModelConfig model, String configPrefix, NaruModelCapabilities capabilities) {
        this(provider, model, configPrefix, capabilities, false, null);
    }

    public NaruModelProtocolOllamaNative(NaruModelProvider provider, NaruModelConfig model, String configPrefix, NaruModelCapabilities capabilities, boolean local, NDuration defaultReadTimeout) {
        super(provider,model, configPrefix,
                "api/chat",
                capabilities,
                new NaruOllamaNativeRequestSerializer(),
                new NaruOllamaNativeResponseParser(),
                local, defaultReadTimeout);
    }

    /**
     * Resolves the {@code think} flag, in decreasing precedence:
     *
     * <ol>
     *   <li>{@code ollama.think} already on the request, which is a per-request
     *       override and beats configuration;</li>
     *   <li>the {@code model.thinking} setting, published into the request env by
     *       {@code NaruModelProtocolBase#applyThinking} -- an explicit
     *       {@code false} here is how reasoning gets switched off for a model that
     *       would otherwise reason;</li>
     *   <li>the model's declared capability.</li>
     * </ol>
     *
     * <p>The capability is the fallback, not a guess: Ollama reports a reasoning
     * model in {@code /api/show}, and that is the only thing that distinguishes a
     * model which can be asked to think from one that will refuse the request.
     */
    @Override
    protected NaruModelRequest preprocessRequest(NaruModelRequest mrequest, NaruModelContext context) {
        NaruModelRequest request = super.preprocessRequest(mrequest, context);
        if (request.env() != null && request.env().containsKey(THINK_ENV)) {
            return request;
        }
        Map<String, NElement> env = new java.util.HashMap<>(
                request.env() == null ? java.util.Collections.emptyMap() : request.env());
        NaruThinkingResolution resolution = request.thinkingResolution();
        NElement thinkValue = ollamaThink(resolution, context);
        if (thinkValue != null) {
            env.put(THINK_ENV, thinkValue);
            if (thinkValue.isAnyString()) {
                env.put(THINK_LEVEL_ENV, NElement.ofBoolean(true));
            }
        }
        return request.withMessages(request.messages()).withEnv(env);
    }

    /**
     * Ollama accepts {@code think:true|false} or, for models whose
     * {@code /api/show} advertises named levels (gpt-oss), one of those names.
     *
     * <p>An unset setting is <b>not</b> "do not think" here: Ollama returns no
     * reasoning at all unless asked, so the capability is the default. This is the
     * protocol's own default, distinct from the neutral resolution's
     * {@code NONE_SENT} which means "the setting adds nothing".
     */
    private NElement ollamaThink(NaruThinkingResolution resolution, NaruModelContext context) {
        if (resolution == null || resolution.hasError()) {
            return null;
        }
        NaruThinkingRequest request = resolution.request();
        if (request.thinkingType() == NaruThinkingRequest.ThinkingType.DISABLED) {
            return NElement.ofBoolean(false);
        }
        boolean canUseLevels = capabilities.thinkingCapability().depthKind()
                == net.thevpc.naru.api.model.NaruThinkingCapability.DepthKind.LADDER;
        switch (request.depthType()) {
            case LEVEL:
                return canUseLevels ? NElement.ofString(request.level())
                        : NElement.ofBoolean(true);
            case BUDGET:
                if (canUseLevels) {
                    String level = NaruThinkingTuning.from(context)
                            .levelForBudget(request.budget(), capabilities.thinkingCapability());
                    if (level != null) {
                        return NElement.ofString(level);
                    }
                }
                return NElement.ofBoolean(request.budget() != 0);
            case NONE_SENT:
            default:
                if (request.thinkingType() == NaruThinkingRequest.ThinkingType.ENABLED
                        || request.thinkingType() == NaruThinkingRequest.ThinkingType.MODE) {
                    return NElement.ofBoolean(true);
                }
                // default: send nothing and let Ollama use its own model default
                return null;
        }
    }

    @Override
    public NaruResponse chatStream(NaruModelRequest request, NaruModelContext context, NaruStreamHandler handler) {
        if (!capabilities.isStreaming()) {
            return super.chatStream(request, context, handler);
        }
        return streamChat(request, context,
                new NaruOllamaNativeStreamParser(providerName(), handler, model));
    }
}
