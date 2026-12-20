package net.thevpc.naru.api.model;

/** Wire protocol contract for batched embeddings. */
public interface NaruEmbeddingProtocol {
    NaruEmbeddingResponse embed(NaruEmbeddingRequest request, NaruModelContext context);
}
