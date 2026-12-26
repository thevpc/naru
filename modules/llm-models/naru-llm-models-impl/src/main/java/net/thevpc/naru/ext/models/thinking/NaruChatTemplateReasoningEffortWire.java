package net.thevpc.naru.ext.models.thinking;

import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruThinkingResolution;
import net.thevpc.naru.api.model.NaruThinkingRequest;
import net.thevpc.nuts.elem.NObjectElementBuilder;

/**
 * llama.cpp's OpenAI-compatible effort field: top-level {@code reasoning_effort}.
 *
 * <p>Recent llama-server builds accept this documented field and pass a level to
 * the chat template; {@code none} (or {@code off}) disables reasoning. The
 * capability's ladder levels come from {@code /props}
 * {@code chat_template_caps.reasoning_effort_levels}, so only verified names are
 * sent. The server's startup {@code --reasoning-budget} flag is deliberately not
 * modeled here: it is not a request field and does not define a budget axis.
 */
public class NaruChatTemplateReasoningEffortWire implements NaruThinkingWire {

    public static final NaruChatTemplateReasoningEffortWire INSTANCE =
            new NaruChatTemplateReasoningEffortWire();

    @Override
    public void apply(NObjectElementBuilder body, NaruThinkingResolution resolution,
                      NaruModelConfig model, NaruModelContext context) {
        if (resolution == null || resolution.hasError()) {
            return;
        }
        NaruThinkingRequest r = resolution.request();
        switch (r.thinkingType()) {
            case DISABLED:
                body.set("reasoning_effort", "none");
                return;
            default:
                break;
        }
        if (r.depthType() == NaruThinkingRequest.DepthType.LEVEL) {
            body.set("reasoning_effort", r.level());
            return;
        }
        if (r.thinkingType() == NaruThinkingRequest.ThinkingType.NONE_SENT
                && r.depthType() == NaruThinkingRequest.DepthType.NONE_SENT
                && resolution.capability() != null
                && !resolution.capability().thinksByDefault()) {
            // The capability's default is off; make that explicit instead of
            // letting a server template that reasons-by-default stay on.
            body.set("reasoning_effort", "none");
        }
    }
}
