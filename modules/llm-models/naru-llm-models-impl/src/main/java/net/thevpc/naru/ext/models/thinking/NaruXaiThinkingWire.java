package net.thevpc.naru.ext.models.thinking;

import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruThinkingResolution;
import net.thevpc.naru.api.model.NaruThinkingRequest;
import net.thevpc.nuts.elem.NObjectElementBuilder;

/** xAI Grok: reasoning effort plus removal of parameters the endpoint rejects. */
public class NaruXaiThinkingWire implements NaruThinkingWire {

    public static final NaruXaiThinkingWire INSTANCE = new NaruXaiThinkingWire();

    @Override
    public void apply(NObjectElementBuilder body, NaruThinkingResolution resolution,
                      NaruModelConfig model, NaruModelContext context) {
        if (resolution == null || resolution.hasError()) {
            return;
        }
        NaruThinkingRequest r = resolution.request();
        boolean active = r.thinkingType() != NaruThinkingRequest.ThinkingType.DISABLED
                && (r.thinkingType() != NaruThinkingRequest.ThinkingType.NONE_SENT
                || r.depthType() != NaruThinkingRequest.DepthType.NONE_SENT);
        if (active) {
            // Chat Completions returns 400 for stop on reasoning models, and does
            // not support the penalty fields (which NARU never sends).
            body.remove("stop");
        }
        NaruOpenAiThinkingWire.INSTANCE.apply(body, resolution, model, context);
    }
}
