package net.thevpc.naru.ext.models.thinking;

import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruThinkingResolution;
import net.thevpc.naru.api.model.NaruThinkingRequest;
import net.thevpc.nuts.elem.NObjectElementBuilder;

/** Alibaba DashScope OpenAI-compatible toggle: {@code enable_thinking}. */
public class NaruQwenThinkingWire implements NaruThinkingWire {

    public static final NaruQwenThinkingWire INSTANCE = new NaruQwenThinkingWire();

    @Override
    public void apply(NObjectElementBuilder body, NaruThinkingResolution resolution,
                      NaruModelConfig model, NaruModelContext context) {
        if (resolution == null || resolution.hasError()) {
            return;
        }
        NaruThinkingRequest r = resolution.request();
        boolean enabled;
        switch (r.thinkingType()) {
            case DISABLED:
                enabled = false;
                break;
            case ENABLED:
            case MODE:
                enabled = true;
                break;
            default:
                if (r.depthType() == NaruThinkingRequest.DepthType.NONE_SENT) {
                    return;
                }
                enabled = true;
                break;
        }
        if (r.depthType() == NaruThinkingRequest.DepthType.BUDGET && r.budget() == 0) {
            enabled = false;
        }
        body.set("enable_thinking", enabled);
    }
}
