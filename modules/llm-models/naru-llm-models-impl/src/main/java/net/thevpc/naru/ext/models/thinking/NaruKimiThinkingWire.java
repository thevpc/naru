package net.thevpc.naru.ext.models.thinking;

import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruThinkingResolution;
import net.thevpc.naru.api.model.NaruThinkingRequest;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;

/**
 * Kimi K2.x thinking mode object. K3 uses the OpenAI effort wire.
 *
 * <p>K2.6 also accepts {@code thinking.keep="all"} for Preserved Thinking
 * across turns; K2.5 does not, so the field is only added for a K2.6 model.
 * K2.7 code always preserves thinking and its preset intentionally sends
 * nothing.
 */
public class NaruKimiThinkingWire implements NaruThinkingWire {

    public static final NaruKimiThinkingWire INSTANCE = new NaruKimiThinkingWire();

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
        NObjectElementBuilder thinking = NElement.ofObjectBuilder()
                .set("type", enabled ? "enabled" : "disabled");
        String modelName = model == null ? null : model.model();
        if (enabled && modelName != null && modelName.toLowerCase(java.util.Locale.ROOT)
                .startsWith("kimi-k2.6")) {
            thinking.set("keep", "all");
        }
        body.set("thinking", thinking.build());
    }
}
