package net.thevpc.naru.ext.models.thinking;

import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruThinkingResolution;
import net.thevpc.naru.api.model.NaruThinkingRequest;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;

/** Kimi K2.x thinking mode object. K3 uses the OpenAI effort wire. */
public class NaruKimiThinkingWire implements NaruThinkingWire {

    public static final NaruKimiThinkingWire INSTANCE = new NaruKimiThinkingWire();

    @Override
    public void apply(NObjectElementBuilder body, NaruThinkingResolution resolution,
                      NaruModelConfig model, NaruModelContext context) {
        if (resolution == null || resolution.hasError()) {
            return;
        }
        NaruThinkingRequest r = resolution.request();
        boolean enabled = r.thinkingType() != NaruThinkingRequest.ThinkingType.DISABLED
                && (r.thinkingType() != NaruThinkingRequest.ThinkingType.NONE_SENT
                || r.depthType() != NaruThinkingRequest.DepthType.NONE_SENT);
        body.set("thinking", NElement.ofObjectBuilder()
                .set("type", enabled ? "enabled" : "disabled")
                .build());
    }
}
