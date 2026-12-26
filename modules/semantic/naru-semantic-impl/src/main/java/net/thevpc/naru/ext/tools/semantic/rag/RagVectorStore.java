package net.thevpc.naru.ext.tools.semantic.rag;

import java.util.List;

/** Backing vector index for the first-party RAG pipeline. */
public interface RagVectorStore {
    String name();

    void upsert(RagChunk chunk, float[] vector);

    void deleteDocument(String documentId);

    void clear();

    int size();

    List<RagHit> search(float[] queryVector, int topK);
}
