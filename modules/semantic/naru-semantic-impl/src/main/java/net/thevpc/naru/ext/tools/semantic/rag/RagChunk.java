package net.thevpc.naru.ext.tools.semantic.rag;

/** One retrievable chunk of a document, with stable position metadata. */
public record RagChunk(String id, String documentId, String source, int sequence, String text) {
    public RagChunk {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("chunk id is required");
        if (documentId == null || documentId.isBlank()) throw new IllegalArgumentException("documentId is required");
        source = source == null || source.isBlank() ? documentId : source;
        text = text == null ? "" : text;
    }
}
