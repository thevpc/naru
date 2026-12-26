package net.thevpc.naru.ext.tools.semantic.rag;

/** A retrieved chunk and its similarity score. */
public record RagHit(RagChunk chunk, double score) {
}
