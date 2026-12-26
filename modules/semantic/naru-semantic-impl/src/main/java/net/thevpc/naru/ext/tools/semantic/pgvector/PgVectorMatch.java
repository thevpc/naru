package net.thevpc.naru.ext.tools.semantic.pgvector;

import java.util.Map;

/** One similarity match returned by {@link PgVectorStore}. */
public record PgVectorMatch(String id, String content, Map<String, String> metadata, double score) {
    public PgVectorMatch {
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }
}
