package net.thevpc.naru.api.store;

import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Durable sidecar metadata owned by a task's message store: immutable creation timestamps and
 * sequences per message id, plus idempotency key bindings. Stored as one opaque element by
 * each backend so old stores remain compatible and new stores do not need an extra SPI.
 */
public final class NaruMessageStoreState {

    private final Map<String, Instant> createdAt = new LinkedHashMap<>();
    private final Map<String, Long> sequence = new LinkedHashMap<>();
    private final Map<String, String> keys = new LinkedHashMap<>();

    public static NaruMessageStoreState of(NElement element) {
        NaruMessageStoreState s = new NaruMessageStoreState();
        if (element == null || !element.isAnyObject()) {
            return s;
        }
        NObjectElement o = element.asObject().get();
        NElement dates = o.get("createdAt").orNull();
        if (dates != null && dates.isAnyObject()) {
            for (var pair : dates.asObject().get().namedPairs()) {
                String id = pair.key().asStringValue().orNull();
                String value = pair.value().asStringValue().orNull();
                if (id != null && value != null) {
                    try {
                        s.createdAt.put(id, Instant.parse(value));
                    } catch (RuntimeException ignored) {
                    }
                }
            }
        }
        NElement seqs = o.get("sequence").orNull();
        if (seqs != null && seqs.isAnyObject()) {
            for (var pair : seqs.asObject().get().namedPairs()) {
                String id = pair.key().asStringValue().orNull();
                long value = pair.value().asLongValue().orElse(-1L);
                if (id != null && value >= 0) {
                    s.sequence.put(id, value);
                }
            }
        }
        NElement ks = o.get("keys").orNull();
        if (ks != null && ks.isAnyObject()) {
            for (var pair : ks.asObject().get().namedPairs()) {
                String key = pair.key().asStringValue().orNull();
                String id = pair.value().asStringValue().orNull();
                if (key != null && id != null) {
                    s.keys.put(key, id);
                }
            }
        }
        return s;
    }

    public NElement toElement() {
        NObjectElementBuilder root = NObjectElementBuilder.of();
        NObjectElementBuilder dates = NObjectElementBuilder.of();
        for (Map.Entry<String, Instant> e : createdAt.entrySet()) {
            dates.set(e.getKey(), e.getValue().toString());
        }
        root.set("createdAt", dates.build());
        NObjectElementBuilder seqs = NObjectElementBuilder.of();
        for (Map.Entry<String, Long> e : sequence.entrySet()) {
            seqs.set(e.getKey(), NElement.ofNumber(e.getValue()));
        }
        root.set("sequence", seqs.build());
        NObjectElementBuilder ks = NObjectElementBuilder.of();
        for (Map.Entry<String, String> e : keys.entrySet()) {
            ks.set(e.getKey(), e.getValue());
        }
        root.set("keys", ks.build());
        return root.build();
    }

    public Instant createdAt(String id) {
        return id == null ? null : createdAt.get(id);
    }

    public Long storedSequence(String id) {
        return id == null ? null : sequence.get(id);
    }

    /** Creation sequence for an id, falling back to the legacy numeric-id parse. */
    public long sequenceFor(String id) {
        Long seq = storedSequence(id);
        if (seq != null) {
            return seq;
        }
        return defaultSequence(id);
    }

    public static long defaultSequence(String id) {
        if (id == null) {
            return 0L;
        }
        try {
            return Long.parseLong(id);
        } catch (RuntimeException ignored) {
            return id.hashCode() & 0x7fffffffL;
        }
    }

    /** Next monotonic sequence strictly above every supplied id. */
    public long nextSequence(Iterable<String> existingIds) {
        long max = 0L;
        for (String id : existingIds) {
            max = Math.max(max, sequenceFor(id));
        }
        for (Long s : sequence.values()) {
            if (s != null) {
                max = Math.max(max, s);
            }
        }
        return max + 1;
    }

    public String idForKey(String key) {
        return key == null ? null : keys.get(key);
    }

    public boolean isEmpty() {
        return createdAt.isEmpty() && sequence.isEmpty() && keys.isEmpty();
    }

    public void bindKey(String key, String id) {
        if (key != null && id != null) {
            keys.put(key, id);
        }
    }

    public void recordCreated(String id, Instant when, long seq) {
        if (id == null) {
            return;
        }
        if (when != null) {
            createdAt.putIfAbsent(id, when);
        }
        sequence.putIfAbsent(id, seq);
    }

    public void remove(String id) {
        if (id == null) {
            return;
        }
        createdAt.remove(id);
        sequence.remove(id);
        keys.entrySet().removeIf(e -> id.equals(e.getValue()));
    }

    /** Copies the metadata (used when an operation needs to load, mutate, and save atomically). */
    public NaruMessageStoreState copy() {
        NaruMessageStoreState s = new NaruMessageStoreState();
        s.createdAt.putAll(createdAt);
        s.sequence.putAll(sequence);
        s.keys.putAll(keys);
        return s;
    }

    public int size() {
        return Math.max(createdAt.size(), sequence.size());
    }
}
