package net.thevpc.naru.api.model;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.nuts.elem.NArrayElementBuilder;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;
import net.thevpc.nuts.elem.NToElement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Snapshot of registered model capabilities, cached per session. */
public final class NaruModelCapabilityCatalog {

    private static final Map<String, List<Entry>> CACHE = new ConcurrentHashMap<>();

    public record Entry(String provider, String model, long contextLength,
                        boolean tools, boolean vision, boolean thinking,
                        boolean streaming, boolean free, boolean local,
                        List<String> keys) implements NToElement {
        public NElement toElement() {
            return NObjectElementBuilder.of()
                    .set("provider", provider)
                    .set("model", model)
                    .set("contextLength", contextLength)
                    .set("tools", tools)
                    .set("vision", vision)
                    .set("thinking", thinking)
                    .set("streaming", streaming)
                    .set("free", free)
                    .set("local", local)
                    .set("keys", NElement.of(keys))
                    .build();
        }
    }

    private NaruModelCapabilityCatalog() {
    }

    public static List<Entry> snapshot(NaruSession session, boolean refresh) {
        if (session == null) return List.of();
        String cacheKey = session.uuid();
        if (!refresh) {
            List<Entry> cached = CACHE.get(cacheKey);
            if (cached != null) return cached;
        }
        List<Entry> out = new ArrayList<>();
        try {
            List<NaruModelInfo> infos = session.registry().modelsInfos(session);
            for (NaruModelInfo info : infos) {
                if (info == null) continue;
                out.add(entryOf(info));
            }
        } catch (RuntimeException ignored) {
        }
        out = Collections.unmodifiableList(out);
        CACHE.put(cacheKey, out);
        return out;
    }

    public static Entry entryOf(NaruModelInfo info) {
        NaruModelCapabilities c = info == null ? null : info.capabilities();
        List<String> keys = c == null ? List.of() : new ArrayList<>(c.keys());
        return new Entry(
                info == null ? null : info.provider(),
                info == null ? null : info.model(),
                c == null ? -1L : c.contextLength(),
                c != null && c.isTools(),
                c != null && c.isVision(),
                c != null && c.isThinking(),
                c == null || c.isStreaming(),
                c != null && c.isFree(),
                c != null && c.isLocal(),
                keys);
    }

    public static NElement toElement(List<Entry> entries) {
        NArrayElementBuilder arr = NElement.ofArrayBuilder();
        for (Entry e : entries) arr.add(e.toElement());
        return NObjectElementBuilder.of().set("models", arr.build()).build();
    }

    public static void invalidate(NaruSession session) {
        if (session != null && session.uuid() != null) CACHE.remove(session.uuid());
    }
}
