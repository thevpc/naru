package net.thevpc.naru.ext.models.thinking;

import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruThinkingResolution;
import net.thevpc.naru.api.model.NaruThinkingRequest;
import net.thevpc.nuts.elem.NObjectElementBuilder;

/**
 * OpenAI-compatible depth field: {@code reasoning_effort}.
 *
 * <p>The thinking axis has no separate Chat Completions field here; when the
 * model exposes a thinking toggle but the same wire is used, {@code off} becomes
 * {@code none}.
 */
public class NaruOpenAiThinkingWire implements NaruThinkingWire {

    public static final NaruOpenAiThinkingWire INSTANCE = new NaruOpenAiThinkingWire();

    @Override
    public void apply(NObjectElementBuilder body, NaruThinkingResolution resolution,
                      NaruModelConfig model, NaruModelContext context) {
        if (resolution == null || resolution.hasError()) {
            return;
        }
        NaruThinkingRequest r = resolution.request();
        if (r.thinkingType() == NaruThinkingRequest.ThinkingType.DISABLED) {
            body.set("reasoning_effort", "none");
            return;
        }
        switch (r.depthType()) {
            case LEVEL:
                body.set("reasoning_effort", r.level());
                break;
            case BUDGET:
                body.set("reasoning_effort", effortFor(r.budget()));
                break;
            case NONE_SENT:
            default:
                if (r.thinkingType() == NaruThinkingRequest.ThinkingType.ENABLED
                        || r.thinkingType() == NaruThinkingRequest.ThinkingType.MODE) {
                    body.set("reasoning_effort", "medium");
                }
                break;
        }
    }

    static String effortFor(int tokens) {
        if (tokens < 0) {
            return "medium";
        }
        if (tokens <= 1024) {
            return "minimal";
        }
        if (tokens <= 4096) {
            return "low";
        }
        if (tokens <= 16384) {
            return "medium";
        }
        return "high";
    }
}
