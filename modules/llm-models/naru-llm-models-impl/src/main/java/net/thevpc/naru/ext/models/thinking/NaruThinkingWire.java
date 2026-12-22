package net.thevpc.naru.ext.models.thinking;

import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruThinkingResolution;
import net.thevpc.nuts.elem.NObjectElementBuilder;

/**
 * Translates one neutral thinking decision into one provider's wire fields.
 *
 * <p>Implemented by the protocol/provider that owns the dialect, never by the
 * generic request serializer. The serializer asks the adapter once; an adapter
 * that does not recognise the provider sends nothing, which is the correct
 * behaviour for a control shape that could not be verified.
 */
public interface NaruThinkingWire {

    NaruThinkingWire NONE = (body, resolution, model, context) -> {
    };

    void apply(NObjectElementBuilder body, NaruThinkingResolution resolution,
               NaruModelConfig model, NaruModelContext context);
}
