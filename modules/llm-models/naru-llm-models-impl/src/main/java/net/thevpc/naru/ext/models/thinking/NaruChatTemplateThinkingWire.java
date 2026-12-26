package net.thevpc.naru.ext.models.thinking;

import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruThinkingResolution;
import net.thevpc.naru.api.model.NaruThinkingRequest;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;

/** NVIDIA/llama.cpp template dialect: {@code chat_template_kwargs.thinking}. */
public class NaruChatTemplateThinkingWire implements NaruThinkingWire {

    public static final NaruChatTemplateThinkingWire INSTANCE = new NaruChatTemplateThinkingWire();

    @Override
    public void apply(NObjectElementBuilder body, NaruThinkingResolution resolution,
                      NaruModelConfig model, NaruModelContext context) {
        if (resolution == null || resolution.hasError()) {
            return;
        }
        NaruThinkingRequest r = resolution.request();
        if (r.thinkingType() == NaruThinkingRequest.ThinkingType.NONE_SENT
                && r.depthType() == NaruThinkingRequest.DepthType.NONE_SENT) {
            // default sends nothing; only an explicit off/on/depth writes a field
            return;
        }
        boolean enabled = r.thinkingType() != NaruThinkingRequest.ThinkingType.DISABLED
                && (r.thinkingType() != NaruThinkingRequest.ThinkingType.NONE_SENT
                || r.depthType() != NaruThinkingRequest.DepthType.NONE_SENT);
        NObjectElementBuilder kwargs = NElement.ofObjectBuilder().set("thinking", enabled);
        if (enabled && r.depthType() == NaruThinkingRequest.DepthType.LEVEL) {
            kwargs.set("reasoning_effort", r.level());
        }
        body.set("chat_template_kwargs", kwargs.build());
    }
}
