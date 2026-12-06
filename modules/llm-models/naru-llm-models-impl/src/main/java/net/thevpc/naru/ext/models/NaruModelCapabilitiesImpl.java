package net.thevpc.naru.ext.models;

import net.thevpc.naru.api.model.NaruModelCapabilities;
import net.thevpc.naru.api.model.NaruCachingMode;
import net.thevpc.naru.api.model.NaruThinkingCapability;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElement;

import java.util.*;

public class NaruModelCapabilitiesImpl implements NaruModelCapabilities {
    public static final NaruModelCapabilitiesImpl UNKNOWN = new NaruModelCapabilitiesImpl(false, false, false, false, -1, NaruCachingMode.NONE);
    private final boolean vision;
    private final boolean tools;
    private final boolean embedding;
    private final long contextLength;
    private final NaruCachingMode cachingMode;
    private final boolean streaming;
    private final boolean free;
    private final boolean local;
    private final NaruThinkingCapability thinkingCapability;

    public NaruModelCapabilitiesImpl(NElement element) {
        NObjectElement o = element.asObject().get();
        vision = o.getBooleanValue("vision").orElse(false);
        tools = o.getBooleanValue("tools").orElse(false);
        thinkingCapability = thinkingCapabilityOf(o);
        embedding = o.getBooleanValue("embedding").orElse(false);
        contextLength = o.getLongValue("contextLength").orElse(-1L);
        cachingMode = o.getStringValue("cachingMode")
                .map(NaruCachingMode::valueOf)
                .orElse(NaruCachingMode.NONE);
        // absent means true: capabilities written before streaming existed are
        // models on the same wire protocols, which all stream
        streaming = o.getBooleanValue("streaming").orElse(true);
        free = o.getBooleanValue("free").orElse(false);
        local = o.getBooleanValue("local").orElse(false);
    }

    /**
     * Convenience for genuinely unknown capabilities, where no caching claim can
     * be justified. Providers that do support caching must use the six-argument
     * constructor so the mode is stated rather than inferred.
     */
    public NaruModelCapabilitiesImpl(boolean vision, boolean tools, boolean thinking, boolean embedding, long contextLength) {
        this(vision, tools, thinking, embedding, contextLength, NaruCachingMode.NONE);
    }

    public NaruModelCapabilitiesImpl(boolean vision, boolean tools, boolean thinking, boolean embedding, long contextLength, NaruCachingMode cachingMode) {
        this(vision, tools, thinking, embedding, contextLength, cachingMode, true);
    }

    public NaruModelCapabilitiesImpl(boolean vision, boolean tools, boolean thinking, boolean embedding, long contextLength, NaruCachingMode cachingMode, boolean streaming) {
        this(vision, tools, thinking, embedding, contextLength, cachingMode, streaming, false, false);
    }

    public NaruModelCapabilitiesImpl(boolean vision, boolean tools, boolean thinking, boolean embedding, long contextLength, NaruCachingMode cachingMode, boolean streaming, boolean free) {
        this(vision, tools, thinking, embedding, contextLength, cachingMode, streaming, free, false);
    }

    public NaruModelCapabilitiesImpl(boolean vision, boolean tools, boolean thinking, boolean embedding, long contextLength, NaruCachingMode cachingMode, boolean streaming, boolean free, boolean local) {
        this(vision, tools, thinking, embedding, contextLength, cachingMode, streaming, free, local,
                legacyToggle(thinking));
    }

    /**
     * The full constructor, including the control shape. A provider that knows
     * more than on/off uses this; every older constructor keeps its meaning and
     * derives a plain toggle.
     */
    public NaruModelCapabilitiesImpl(boolean vision, boolean tools, boolean thinking, boolean embedding,
                                     long contextLength, NaruCachingMode cachingMode, boolean streaming,
                                     boolean free, boolean local, NaruThinkingCapability thinkingCapability) {
        this.vision = vision;
        this.tools = tools;
        this.thinkingCapability = thinkingCapability == null ? legacyToggle(thinking) : thinkingCapability;
        this.embedding = embedding;
        this.contextLength = contextLength;
        this.cachingMode = cachingMode == null ? NaruCachingMode.NONE : cachingMode;
        this.streaming = streaming;
        this.free = free;
        this.local = local;
    }

    /** A copy with a different thinking control, used to apply a declaration or preset. */
    public NaruModelCapabilitiesImpl withThinkingCapability(NaruThinkingCapability capability) {
        return new NaruModelCapabilitiesImpl(vision, tools, capability != null && capability.isThinking(),
                embedding, contextLength, cachingMode, streaming, free, local, capability);
    }

    private static NaruThinkingCapability legacyToggle(boolean thinking) {
        return thinking ? NaruThinkingCapability.builder()
                .reasoning(NaruThinkingCapability.Reasoning.OPTIONAL)
                .thinksByDefault(true)
                .canDisable(true)
                .thinking(NaruThinkingCapability.ThinkingKind.TOGGLE)
                .exposure(NaruThinkingCapability.Exposure.NATIVE)
                .build() : NaruThinkingCapability.none();
    }

    private static NaruThinkingCapability thinkingCapabilityOf(NObjectElement o) {
        if (o == null) {
            return NaruThinkingCapability.none();
        }
        NElement cap = o.get("thinkingCapability").orNull();
        if (cap != null && cap.isAnyObject()) {
            NObjectElement c = cap.asObject().get();
            String declaration = c.getStringValue("declaration").orNull();
            if (declaration != null && !declaration.isBlank()) {
                try {
                    return NaruThinkingCapability.parse(declaration);
                } catch (RuntimeException ignored) {
                    // fall through to the legacy field shapes
                }
            }
            String kind = c.getStringValue("kind").orElse("none");
            String exposureText = c.getStringValue("exposure").orNull();
            NaruThinkingCapability.Exposure exposure = NaruThinkingCapability.Exposure.NATIVE;
            if (exposureText != null) {
                try {
                    exposure = NaruThinkingCapability.Exposure.valueOf(exposureText);
                } catch (IllegalArgumentException ignored) {
                }
            }
            NaruThinkingCapability.Reasoning reasoning = NaruThinkingCapability.Reasoning.OPTIONAL;
            String reasoningText = c.getStringValue("reasoning").orNull();
            if (reasoningText != null) {
                try {
                    reasoning = NaruThinkingCapability.Reasoning.valueOf(reasoningText.toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException ignored) {
                }
            }
            boolean thinksByDefault = c.getBooleanValue("thinksByDefault").orElse(reasoning != NaruThinkingCapability.Reasoning.NEVER);
            boolean canDisable = c.getBooleanValue("canDisable").orElse(true);
            String wire = c.getStringValue("wire").orNull();
            NaruThinkingCapability.Builder b = NaruThinkingCapability.builder()
                    .reasoning(reasoning).thinksByDefault(thinksByDefault)
                    .canDisable(canDisable).exposure(exposure).wire(wire);
            switch (kind.toUpperCase(Locale.ROOT)) {
                case "TOGGLE":
                    return b.thinking(NaruThinkingCapability.ThinkingKind.TOGGLE).build();
                case "LEVELS": {
                    List<String> levels = new ArrayList<>();
                    c.getArray("levels").ifPresent(a -> {
                        for (NElement e : a.children()) {
                            String s = e.asStringValue().orNull();
                            if (s != null) levels.add(s);
                        }
                    });
                    return b.ladder(c.getStringValue("defaultLevel").orNull(),
                            levels.toArray(new String[0])).build();
                }
                case "BUDGET":
                    return b.budget(c.getIntValue("minBudget").orElse(0),
                            c.getIntValue("maxBudget").orElse(0),
                            c.getIntValue("defaultBudget").orElse(0),
                            c.getBooleanValue("supportsDynamic").orElse(false)).build();
                case "NONE":
                default:
                    return b.build();
            }
        }
        boolean thinking = o.getBooleanValue("thinking").orElse(false);
        return thinking ? NaruThinkingCapability.builder()
                .reasoning(NaruThinkingCapability.Reasoning.OPTIONAL)
                .thinksByDefault(true)
                .canDisable(true)
                .thinking(NaruThinkingCapability.ThinkingKind.TOGGLE)
                .exposure(NaruThinkingCapability.Exposure.NATIVE)
                .build()
                : NaruThinkingCapability.none();
    }

    @Override
    public boolean isStreaming() {
        return streaming;
    }

    @Override
    public boolean isFree() {
        return free;
    }

    @Override
    public boolean isLocal() {
        return local;
    }

    public long contextLength() {
        return contextLength;
    }

    @Override
    public NaruCachingMode cachingMode() {
        return cachingMode;
    }

    @Override
    public boolean isVision() {
        return vision;
    }

    @Override
    public boolean isTools() {
        return tools;
    }

    @Override
    public boolean isThinking() {
        return thinkingCapability.isThinking();
    }

    @Override
    public NaruThinkingCapability thinkingCapability() {
        return thinkingCapability;
    }

    @Override
    public boolean isEmbedding() {
        return embedding;
    }

    @Override
    public boolean equals(Object o) {
        if (o == null || getClass() != o.getClass()) return false;
        NaruModelCapabilitiesImpl that = (NaruModelCapabilitiesImpl) o;
        return vision == that.vision && tools == that.tools && embedding == that.embedding
                && contextLength == that.contextLength && cachingMode == that.cachingMode
                && streaming == that.streaming && free == that.free && local == that.local
                && thinkingCapability.equals(that.thinkingCapability);
    }

    @Override
    public boolean isTextOnly() {
        return !vision && !tools && !isThinking() && !embedding;
    }

    @Override
    public Set<String> keys() {
        Set<String> k = new TreeSet<>();
        if (vision) {
            k.add("vision");
        }
        if (tools) {
            k.add("tools");
        }
        if (isThinking()) {
            k.add("thinking");
        }
        if (embedding) {
            k.add("embedding");
        }
        if (cachingMode != NaruCachingMode.NONE) {
            k.add("cache:" + cachingMode.name().toLowerCase(Locale.ROOT));
        }
        if (free) {
            k.add("free");
        }
        if (local) {
            k.add("local");
        }
        // streaming is deliberately absent: these keys describe what a model can
        // do with the content it is given, and streaming says nothing about that.
        // It is a property of the transport, true for nearly every model, so
        // listing it would add a permanent extra entry to every model's summary
        // without telling the reader anything.
        if (k.isEmpty()) {
            k.add("text-only");
        }
        return Collections.unmodifiableSet(k);
    }

    @Override
    public int hashCode() {
        return Objects.hash(vision, tools, embedding, contextLength, cachingMode, streaming, free, local,
                thinkingCapability);
    }

    @Override
    public String toString() {
        return toElement().toString();
    }

    @Override
    public NElement toElement() {
        return NElement.ofTupleBuilder("Capabilities")
                .set("vision", vision)
                .set("tools", tools)
                .set("thinking", isThinking())
                .set("embedding", embedding)
                .set("contextLength", contextLength)
                .set("cachingMode", cachingMode.name())
                .set("streaming", streaming)
                .set("free", free)
                .set("local", local)
                .set("thinkingCapability", thinkingCapabilityElement(thinkingCapability))
                .build()
                ;
    }

    private static NElement thinkingCapabilityElement(NaruThinkingCapability c) {
        if (c == null) {
            return NElement.ofNull();
        }
        return NElement.ofObjectBuilder()
                .set("declaration", c.toString())
                .set("reasoning", c.reasoning().name())
                .set("thinksByDefault", c.thinksByDefault())
                .set("canDisable", c.canDisable())
                .set("thinkingKind", c.thinkingKind().name())
                .set("depthKind", c.depthKind().name())
                .set("exposure", c.exposure().name())
                .set("wire", c.wire())
                .build();
    }
}
