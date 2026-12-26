package net.thevpc.naru.ext.models.thinking;

import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruThinkingResolution;
import net.thevpc.naru.api.model.NaruThinkingRequest;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;

/** llama.cpp / template dialect: {@code chat_template_kwargs.enable_thinking}. */
public class NaruChatTemplateEnableThinkingWire implements NaruThinkingWire {

    public static final NaruChatTemplateEnableThinkingWire INSTANCE = new NaruChatTemplateEnableThinkingWire();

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
        if (r.depthType() == NaruThinkingRequest.DepthType.BUDGET && r.budget() == 0) {
            enabled = false;
        }
        body.set("chat_template_kwargs", NElement.ofObjectBuilder()
                .set("enable_thinking", enabled)
                .build());
    }
}
