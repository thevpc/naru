package net.thevpc.naru.ext.tools.semantic.pgvector;

import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NElementWriter;
import net.thevpc.nuts.elem.NObjectElementBuilder;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Small JDBC integration for PostgreSQL + pgvector. The application owns the
 * {@link DataSource}; this class owns only schema/upsert/search SQL and vector
 * literal formatting, so no PostgreSQL driver is pinned by the semantic module.
 *
 * <p>The table stores one row per chunk: {@code id}, {@code content}, JSONB
 * {@code metadata} and a fixed-dimension {@code vector}. Similarity uses the
 * cosine-distance operator {@code <=>}, ordered ascending so the closest chunk
 * comes first.
 */
public final class PgVectorStore {
    private final DataSource dataSource;
    private final String table;
    private final int dimension;

    public PgVectorStore(DataSource dataSource, String table, int dimension) {
        if (dataSource == null) throw new IllegalArgumentException("dataSource is required");
        this.table = validateTable(table);
        if (dimension <= 0) throw new IllegalArgumentException("vector dimension must be positive");
        this.dimension = dimension;
        this.dataSource = dataSource;
    }

    public String tableName() {
        return table;
    }

    public int dimension() {
        return dimension;
    }

    public String schemaSql() {
        return "CREATE TABLE IF NOT EXISTS " + table + " ("
                + "id text PRIMARY KEY, "
                + "content text NOT NULL, "
                + "metadata jsonb NOT NULL DEFAULT '{}'::jsonb, "
                + "embedding vector(" + dimension + ") NOT NULL)";
    }

    public String indexSql() {
        String idx = table.replace('.', '_') + "_embedding_hnsw";
        return "CREATE INDEX IF NOT EXISTS " + idx + " ON " + table
                + " USING hnsw (embedding vector_cosine_ops)";
    }

    /** Creates the extension, table and HNSW index if they do not exist. */
    public void init() {
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE EXTENSION IF NOT EXISTS vector");
            st.execute(schemaSql());
            st.execute(indexSql());
        } catch (SQLException e) {
            throw new IllegalStateException("pgvector schema initialization failed: " + e.getMessage(), e);
        }
    }

    public void upsert(String id, String content, float[] embedding, Map<String, String> metadata) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("id is required");
        if (content == null) content = "";
        String vector = toVectorLiteral(embedding, dimension);
        String json = toJson(metadata);
        String sql = "INSERT INTO " + table + " (id, content, metadata, embedding) VALUES (?, ?, ?::jsonb, ?::vector) "
                + "ON CONFLICT (id) DO UPDATE SET content = EXCLUDED.content, "
                + "metadata = EXCLUDED.metadata, embedding = EXCLUDED.embedding";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, id);
            ps.setString(2, content);
            ps.setString(3, json);
            ps.setString(4, vector);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("pgvector upsert failed: " + e.getMessage(), e);
        }
    }

    public boolean delete(String id) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("DELETE FROM " + table + " WHERE id = ?")) {
            ps.setString(1, id);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new IllegalStateException("pgvector delete failed: " + e.getMessage(), e);
        }
    }

    /** Deletes rows whose JSON metadata field {@code key} equals {@code value}. */
    public int deleteByMetadata(String key, String value) {
        if (key == null || !key.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("invalid metadata key: " + key);
        }
        String sql = "DELETE FROM " + table + " WHERE metadata ->> '" + key + "' = ?";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, value);
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("pgvector metadata delete failed: " + e.getMessage(), e);
        }
    }

    public void clear() {
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            st.executeUpdate("DELETE FROM " + table);
        } catch (SQLException e) {
            throw new IllegalStateException("pgvector clear failed: " + e.getMessage(), e);
        }
    }

    public int size() {
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT count(*) FROM " + table)) {
            return rs.next() ? rs.getInt(1) : 0;
        } catch (SQLException e) {
            throw new IllegalStateException("pgvector count failed: " + e.getMessage(), e);
        }
    }

    public List<PgVectorMatch> search(float[] query, int topK) {
        if (topK <= 0) return List.of();
        String vector = toVectorLiteral(query, dimension);
        String sql = "SELECT id, content, metadata::text AS metadata_text, "
                + "1 - (embedding <=> ?::vector) AS score FROM " + table
                + " ORDER BY embedding <=> ?::vector LIMIT ?";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, vector);
            ps.setString(2, vector);
            ps.setInt(3, topK);
            try (ResultSet rs = ps.executeQuery()) {
                List<PgVectorMatch> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(new PgVectorMatch(rs.getString("id"), rs.getString("content"),
                            parseMetadata(rs.getString("metadata_text")), rs.getDouble("score")));
                }
                return out;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("pgvector search failed: " + e.getMessage(), e);
        }
    }

    public static String toVectorLiteral(float[] vector, int dimension) {
        if (vector == null || vector.length != dimension) {
            throw new IllegalArgumentException("embedding dimension must be " + dimension
                    + (vector == null ? " (got null)" : " (got " + vector.length + ")"));
        }
        StringBuilder sb = new StringBuilder(vector.length * 10 + 2);
        sb.append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) sb.append(',');
            float v = vector[i];
            if (Float.isNaN(v) || Float.isInfinite(v)) {
                throw new IllegalArgumentException("embedding contains a non-finite value at index " + i);
            }
            sb.append(Float.toString(v));
        }
        sb.append(']');
        return sb.toString();
    }

    private static String toJson(Map<String, String> metadata) {
        NObjectElementBuilder b = NObjectElementBuilder.of();
        if (metadata != null) {
            for (Map.Entry<String, String> e : metadata.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    b.set(e.getKey(), e.getValue());
                }
            }
        }
        return NElementWriter.ofJson().formatPlain(b.build());
    }

    private static Map<String, String> parseMetadata(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            NElement e = NElementReader.ofJson().read(json);
            Map<String, String> out = new LinkedHashMap<>();
            if (e != null && e.isAnyObject()) {
                for (var pair : e.asObject().get().namedPairs()) {
                    String k = pair.key().asStringValue().orNull();
                    String v = pair.value().asStringValue().orNull();
                    if (k != null && v != null) out.put(k, v);
                }
            }
            return out;
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    private static String validateTable(String table) {
        if (table == null || table.isBlank()) throw new IllegalArgumentException("table name is required");
        String trimmed = table.trim();
        for (String part : trimmed.split("\\.", -1)) {
            if (!part.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                throw new IllegalArgumentException("invalid pgvector table name: " + table);
            }
        }
        return trimmed;
    }
}
