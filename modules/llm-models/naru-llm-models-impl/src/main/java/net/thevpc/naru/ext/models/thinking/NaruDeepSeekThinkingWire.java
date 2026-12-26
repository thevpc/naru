package net.thevpc.naru.ext.models.thinking;

import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruThinkingResolution;
import net.thevpc.naru.api.model.NaruThinkingRequest;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;

/** DeepSeek Chat Completions: fused {@code thinking} mode plus effort depth. */
public class NaruDeepSeekThinkingWire implements NaruThinkingWire {

    public static final NaruDeepSeekThinkingWire INSTANCE = new NaruDeepSeekThinkingWire();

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
                enabled = r.depthType() != NaruThinkingRequest.DepthType.NONE_SENT;
                break;
        }
        if (enabled) {
            body.set("thinking", NElement.ofObjectBuilder().set("type", "enabled").build());
            switch (r.depthType()) {
                case LEVEL:
                    body.set("reasoning_effort", r.level());
                    break;
                case BUDGET:
                    if (r.budget() == 0) {
                        body.set("thinking", NElement.ofObjectBuilder().set("type", "disabled").build());
                    } else {
                        body.set("reasoning_effort", NaruOpenAiThinkingWire.effortFor(r.budget()));
                    }
                    break;
                default:
                    break;
            }
        } else {
            body.set("thinking", NElement.ofObjectBuilder().set("type", "disabled").build());
        }
    }
}
