package net.thevpc.naru.ext.tools.semantic.rag;

import net.thevpc.naru.ext.tools.semantic.pgvector.PgVectorMatch;
import net.thevpc.naru.ext.tools.semantic.pgvector.PgVectorStore;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** RAG vector store backed by {@link PgVectorStore}. */
public final class PgVectorRagStore implements RagVectorStore {
    private final PgVectorStore store;

    public PgVectorRagStore(PgVectorStore store) {
        if (store == null) throw new IllegalArgumentException("store is required");
        this.store = store;
    }

    public PgVectorStore pgVector() {
        return store;
    }

    @Override
    public String name() {
        return "pgvector";
    }

    public void init() {
        store.init();
    }

    @Override
    public void upsert(RagChunk chunk, float[] vector) {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("documentId", chunk.documentId());
        metadata.put("source", chunk.source());
        metadata.put("sequence", Integer.toString(chunk.sequence()));
        store.upsert(chunk.id(), chunk.text(), vector, metadata);
    }

    @Override
    public void deleteDocument(String documentId) {
        store.deleteByMetadata("documentId", documentId);
    }

    public boolean deleteChunk(String chunkId) {
        return store.delete(chunkId);
    }

    @Override
    public void clear() {
        store.clear();
    }

    @Override
    public int size() {
        return store.size();
    }

    @Override
    public List<RagHit> search(float[] queryVector, int topK) {
        List<PgVectorMatch> matches = store.search(queryVector, topK);
        List<RagHit> out = new ArrayList<>(matches.size());
        for (PgVectorMatch m : matches) {
            Map<String, String> meta = m.metadata();
            String docId = meta.getOrDefault("documentId", m.id());
            String source = meta.getOrDefault("source", docId);
            int seq = parseInt(meta.get("sequence"));
            out.add(new RagHit(new RagChunk(m.id(), docId, source, seq, m.content()), m.score()));
        }
        return out;
    }

    private static int parseInt(String value) {
        if (value == null || value.isBlank()) return 0;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
