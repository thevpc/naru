package net.thevpc.naru.ext.models.thinking;

import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruThinkingResolution;
import net.thevpc.naru.api.model.NaruThinkingRequest;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;

/** OpenRouter's normalised {@code reasoning} object. */
public class NaruOpenRouterThinkingWire implements NaruThinkingWire {

    public static final NaruOpenRouterThinkingWire INSTANCE = new NaruOpenRouterThinkingWire();

    @Override
    public void apply(NObjectElementBuilder body, NaruThinkingResolution resolution,
                      NaruModelConfig model, NaruModelContext context) {
        if (resolution == null || resolution.hasError()) {
            return;
        }
        NaruThinkingRequest r = resolution.request();
        NObjectElementBuilder reasoning = NElement.ofObjectBuilder();
        boolean sent = true;
        switch (r.thinkingType()) {
            case DISABLED:
                reasoning.set("effort", "none");
                break;
            case MODE:
                reasoning.set("enabled", true);
                break;
            case ENABLED:
                reasoning.set("enabled", true);
                break;
            default:
                sent = false;
                break;
        }
        switch (r.depthType()) {
            case LEVEL:
                reasoning.set("effort", r.level());
                sent = true;
                break;
            case BUDGET:
                if (r.budget() == 0) {
                    reasoning.set("effort", "none");
                } else if (r.budget() < 0) {
                    reasoning.set("enabled", true);
                } else {
                    reasoning.set("max_tokens", r.budget());
                }
                sent = true;
                break;
            default:
                break;
        }
        if (sent) {
            body.set("reasoning", reasoning.build());
        }
    }
}
