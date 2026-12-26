package net.thevpc.naru.ext.tools.semantic.rag;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Default in-process RAG vector store; deterministic cosine similarity over chunks. */
public final class InMemoryRagVectorStore implements RagVectorStore {
    private static final class Entry {
        final RagChunk chunk;
        final float[] vector;

        Entry(RagChunk chunk, float[] vector) {
            this.chunk = chunk;
            this.vector = vector == null ? new float[0] : vector.clone();
        }
    }

    private final Map<String, Entry> entries = new LinkedHashMap<>();

    @Override
    public String name() {
        return "memory";
    }

    @Override
    public synchronized void upsert(RagChunk chunk, float[] vector) {
        if (chunk == null) throw new IllegalArgumentException("chunk is required");
        entries.put(chunk.id(), new Entry(chunk, vector));
    }

    @Override
    public synchronized void deleteDocument(String documentId) {
        entries.values().removeIf(e -> e.chunk.documentId().equals(documentId));
    }

    @Override
    public synchronized void clear() {
        entries.clear();
    }

    @Override
    public synchronized int size() {
        return entries.size();
    }

    @Override
    public synchronized List<RagHit> search(float[] queryVector, int topK) {
        if (queryVector == null || topK <= 0 || entries.isEmpty()) return List.of();
        List<RagHit> hits = new ArrayList<>();
        for (Entry e : entries.values()) {
            double score = cosine(queryVector, e.vector);
            if (score > 0) hits.add(new RagHit(e.chunk, score));
        }
        hits.sort((a, b) -> Double.compare(b.score(), a.score()));
        return hits.size() <= topK ? List.copyOf(hits) : List.copyOf(hits.subList(0, topK));
    }

    static double cosine(float[] a, float[] b) {
        int n = Math.min(a.length, b.length);
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < n; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        if (na == 0 || nb == 0) return 0;
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }
}
