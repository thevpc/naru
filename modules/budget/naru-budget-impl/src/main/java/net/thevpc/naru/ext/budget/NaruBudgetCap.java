package net.thevpc.naru.ext.budget;

import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;
import net.thevpc.nuts.elem.NToElement;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** One persisted token cap with optional label selectors. */
public final class NaruBudgetCap implements NToElement {
    private final String id;
    private final long maxTokens;
    private final int warnPercent;
    private final Map<String, String> labels;

    public NaruBudgetCap(String id, long maxTokens, int warnPercent, Map<String, String> labels) {
        this.id = id;
        this.maxTokens = maxTokens;
        this.warnPercent = warnPercent <= 0 ? 80 : Math.min(100, warnPercent);
        this.labels = labels == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(labels));
    }

    public String id() { return id; }
    public long maxTokens() { return maxTokens; }
    public int warnPercent() { return warnPercent; }
    public Map<String, String> labels() { return labels; }

    public boolean appliesTo(Map<String, String> callLabels) {
        if (labels.isEmpty()) return true;
        if (callLabels == null) return false;
        for (Map.Entry<String, String> e : labels.entrySet()) {
            if (!e.getValue().equals(callLabels.get(e.getKey()))) return false;
        }
        return true;
    }

    @Override
    public NElement toElement() {
        NObjectElementBuilder o = NObjectElementBuilder.of()
                .set("id", id)
                .set("maxTokens", maxTokens)
                .set("warnPercent", warnPercent);
        if (!labels.isEmpty()) {
            NObjectElementBuilder l = NObjectElementBuilder.of();
            for (Map.Entry<String, String> e : labels.entrySet()) l.set(e.getKey(), e.getValue());
            o.set("labels", l.build());
        }
        return o.build();
    }

    public static NaruBudgetCap ofElement(NElement e) {
        if (e == null || !e.isAnyObject()) return null;
        NObjectElement o = e.asObject().get();
        String id = o.getStringValue("id").orNull();
        long max = o.getLongValue("maxTokens").orElse(0L);
        if (id == null || id.isBlank() || max <= 0) return null;
        Map<String, String> labels = new LinkedHashMap<>();
        NObjectElement l = o.getObject("labels").orNull();
        if (l != null) {
            for (var p : l.namedPairs()) {
                String k = p.key().asStringValue().orNull();
                String v = p.value().asStringValue().orNull();
                if (k != null && v != null) labels.put(k, v);
            }
        }
        return new NaruBudgetCap(id, max, o.getIntValue("warnPercent").orElse(80), labels);
    }
}
