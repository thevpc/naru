package net.thevpc.naru.ext.tools.semantic.rag;

import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.ext.tools.semantic.document.DocumentTextExtractor;
import net.thevpc.naru.ext.tools.semantic.embed.EmbeddingProviders;
import net.thevpc.naru.ext.tools.semantic.spi.EmbeddingProvider;
import net.thevpc.nuts.io.NPath;

import java.util.ArrayList;
import java.util.List;

/**
 * First-party retrieval-augmented generation pipeline: documents are split into
 * overlapping chunks, embedded through {@link EmbeddingProvider}, indexed in a
 * {@link RagVectorStore} and retrieved as cited context suitable for prompting a
 * session task. The store can be the process-local adapter or the PostgreSQL
 * pgvector adapter.
 */
public final class RagIndex {
    public static final int DEFAULT_CHUNK_SIZE = 800;
    public static final int DEFAULT_OVERLAP = 100;

    private final EmbeddingProvider embedder;
    private final RagVectorStore store;

    public RagIndex(EmbeddingProvider embedder, RagVectorStore store) {
        if (embedder == null) throw new IllegalArgumentException("embedder is required");
        if (store == null) throw new IllegalArgumentException("store is required");
        this.embedder = embedder;
        this.store = store;
    }

    public static RagIndex inMemory(EmbeddingProvider embedder) {
        return new RagIndex(embedder, new InMemoryRagVectorStore());
    }

    /** In-memory index using the task's configured {@code naru.memory.embedding} provider. */
    public static RagIndex inMemoryForTask(NaruTask task) {
        return inMemory(EmbeddingProviders.forTask(task));
    }

    public EmbeddingProvider embedder() {
        return embedder;
    }

    public RagVectorStore store() {
        return store;
    }

    /** Index a text document with the default chunking parameters. */
    public int indexDocument(String documentId, String source, String text) {
        return indexDocument(documentId, source, text, DEFAULT_CHUNK_SIZE, DEFAULT_OVERLAP);
    }

    /** Index a readable file. */
    public int indexFile(String documentId, NPath file) {
        return indexFile(documentId, file, DEFAULT_CHUNK_SIZE, DEFAULT_OVERLAP);
    }

    public int indexFile(String documentId, NPath file, int chunkSize, int overlap) {
        if (file == null) throw new IllegalArgumentException("file is required");
        String text;
        try {
            text = DocumentTextExtractor.extract(file);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException("could not extract document " + file, e);
        }
        return indexDocument(documentId, file.toString(), text, chunkSize, overlap);
    }

    /**
     * Splits {@code text} into overlapping chunks and upserts them into the vector store.
     * Re-indexing the same {@code documentId} replaces its previous chunks with the same id
     * prefix; callers that need exact replacement can use {@link #deleteDocument(String)} first.
     */
    public int indexDocument(String documentId, String source, String text,
                             int chunkSize, int overlap) {
        if (documentId == null || documentId.isBlank()) {
            throw new IllegalArgumentException("documentId is required");
        }
        if (text == null || text.isBlank()) {
            return 0;
        }
        if (chunkSize < 32) throw new IllegalArgumentException("chunkSize must be at least 32");
        if (overlap < 0 || overlap >= chunkSize) {
            throw new IllegalArgumentException("overlap must be in [0, chunkSize)");
        }
        List<String> pieces = split(text, chunkSize, overlap);
        // replacing a document must not leave old tail chunks behind when it gets shorter
        store.deleteDocument(documentId);
        for (int i = 0; i < pieces.size(); i++) {
            RagChunk chunk = new RagChunk(documentId + "#" + i, documentId, source, i, pieces.get(i));
            store.upsert(chunk, embedder.embed(chunk.text()));
        }
        return pieces.size();
    }

    public void deleteDocument(String documentId) {
        store.deleteDocument(documentId);
    }

    public void clear() {
        store.clear();
    }

    public List<RagHit> search(String query, int topK) {
        if (query == null || query.isBlank() || topK <= 0) return List.of();
        return store.search(embedder.embed(query), topK);
    }

    /** Format retrieved chunks as a cited context block. */
    public String formatContext(List<RagHit> hits) {
        if (hits == null || hits.isEmpty()) {
            return "No retrieved context matched the query.";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < hits.size(); i++) {
            RagHit hit = hits.get(i);
            if (i > 0) sb.append("\n\n");
            sb.append("[").append(i + 1).append("] ").append(hit.chunk().source())
                    .append(" (chunk ").append(hit.chunk().sequence())
                    .append(", score=").append(String.format(java.util.Locale.ROOT, "%.2f", hit.score()))
                    .append(")\n").append(hit.chunk().text().trim());
        }
        return sb.toString();
    }

    /**
     * Retrieve and build ready-to-send messages: a system context message carrying the
     * instructions and citations, followed by the user's question.
     */
    public RagPrompt augment(String instructions, String question, int topK) {
        List<RagHit> hits = search(question, topK);
        String context = formatContext(hits);
        String system = (instructions == null || instructions.isBlank()
                ? "Answer using the retrieved context and cite sources as [n]."
                : instructions.trim())
                + "\n\nRetrieved context:\n" + context;
        List<NaruMessage> messages = new ArrayList<>();
        messages.add(NaruMessage.system(system));
        messages.add(NaruMessage.user(question == null ? "" : question));
        return new RagPrompt(question, hits, context, messages);
    }

    static List<String> split(String text, int chunkSize, int overlap) {
        List<String> out = new ArrayList<>();
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        if (normalized.length() <= chunkSize) {
            out.add(normalized);
            return out;
        }
        int start = 0;
        while (start < normalized.length()) {
            int end = Math.min(normalized.length(), start + chunkSize);
            if (end < normalized.length()) {
                // prefer a paragraph/newline/sentence boundary near the end of the window
                int min = start + Math.max(chunkSize / 2, 1);
                int boundary = normalized.lastIndexOf("\n\n", end);
                if (boundary < min) boundary = normalized.lastIndexOf('\n', end);
                if (boundary < min) boundary = normalized.lastIndexOf(". ", end);
                if (boundary >= min) end = boundary + (normalized.charAt(boundary) == '.' ? 1 : 0);
            }
            if (end <= start) end = Math.min(normalized.length(), start + chunkSize);
            out.add(normalized.substring(start, end).trim());
            if (end >= normalized.length()) break;
            start = Math.max(start + 1, end - overlap);
        }
        out.removeIf(String::isBlank);
        return out;
    }
}
