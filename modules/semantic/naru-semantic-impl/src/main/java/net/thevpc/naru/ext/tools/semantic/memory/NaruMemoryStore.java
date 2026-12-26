package net.thevpc.naru.ext.tools.semantic.memory;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.ext.tools.semantic.embed.TfIdfEmbeddingProvider;
import net.thevpc.naru.ext.tools.semantic.spi.EmbeddingProvider;
import net.thevpc.nuts.elem.NArrayElement;
import net.thevpc.nuts.elem.NArrayElementBuilder;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NElementWriter;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;
import net.thevpc.nuts.io.NPath;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persistent, file-backed memory notes with vector search. Entries live under
 * {@code <project>/.naru/local/memory/<scope>.tson}; project and session scopes
 * are separate files. TF-IDF is the default embedding provider; an explicitly
 * disabled provider fails loudly rather than returning a silent empty result.
 */
public final class NaruMemoryStore {
    public static final String EMBEDDING_ENV = "naru.memory.embedding";

    private final NPath root;
    private final EmbeddingProvider embedder;

    public NaruMemoryStore(NPath root, EmbeddingProvider embedder) {
        this.root = root;
        this.embedder = embedder;
    }

    public static NaruMemoryStore forTask(NaruTask task) {
        NaruSession session = task == null ? null : task.session();
        NPath root = session == null || session.agent() == null || session.agent().projectDirectory() == null
                ? (session == null ? NPath.ofTempFolder("naru-memory") : session.sessionDir())
                : session.agent().projectDirectory();
        if (root == null) root = NPath.ofTempFolder("naru-memory");
        String mode = session == null ? null : session.getSessionEnv(EMBEDDING_ENV)
                .map(x -> x.asStringValue().orNull()).orNull();
        EmbeddingProvider provider = ("none".equalsIgnoreCase(mode) || "off".equalsIgnoreCase(mode)
                || "false".equalsIgnoreCase(mode)) ? null : new TfIdfEmbeddingProvider();
        return new NaruMemoryStore(root.resolve(".naru/local/memory"), provider);
    }

    public NPath root() { return root; }

    public String scopeKey(NaruTask task, boolean sessionScope) {
        if (!sessionScope) return "project";
        String uuid = task == null || task.session() == null ? "unknown" : task.session().uuid();
        return "session-" + uuid.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private NPath file(String scope) {
        return root.resolve(scope + ".tson");
    }

    public synchronized List<MemoryEntry> entries(String scope) {
        NPath file = file(scope);
        if (!file.isRegularFile()) return new ArrayList<>();
        try {
            NElement rootEl = NElementReader.ofTson().read(file);
            NObjectElement obj = rootEl.asObject().orNull();
            NArrayElement arr = obj == null ? null : obj.getArray("entries").orNull();
            Map<String, MemoryEntry> out = new LinkedHashMap<>();
            if (arr != null) {
                for (NElement e : arr.children()) {
                    NObjectElement o = e.asObject().orNull();
                    if (o == null) continue;
                    String id = o.getStringValue("id").orNull();
                    String text = o.getStringValue("text").orNull();
                    if (id == null || text == null) continue;
                    String src = o.getStringValue("source").orNull();
                    Instant created = o.getInstantValue("createdAt").orElse(Instant.now());
                    out.put(id, new MemoryEntry(id, text, src, created));
                }
            }
            return new ArrayList<>(out.values());
        } catch (RuntimeException e) {
            throw new IllegalStateException("cannot read memory store " + file + ": " + e.getMessage(), e);
        }
    }

    public synchronized String add(String scope, String text, String source) {
        if (text == null || text.isBlank()) throw new IllegalArgumentException("memory text must not be blank");
        requireEmbedder();
        List<MemoryEntry> entries = entries(scope);
        String src = source == null ? "" : source.trim();
        String id = null;
        for (int i = 0; i < entries.size(); i++) {
            MemoryEntry e = entries.get(i);
            if (!src.isEmpty() && src.equals(e.source())) {
                id = e.id();
                entries.set(i, new MemoryEntry(id, text.trim(), src, Instant.now()));
                break;
            }
        }
        if (id == null) {
            id = "mem-" + (entries.size() + 1);
            while (containsId(entries, id)) {
                id = "mem-" + (Integer.parseInt(id.substring(4)) + 1);
            }
            entries.add(new MemoryEntry(id, text.trim(), src, Instant.now()));
        }
        save(scope, entries);
        return id;
    }

    private static boolean containsId(List<MemoryEntry> entries, String id) {
        for (MemoryEntry e : entries) if (e.id().equals(id)) return true;
        return false;
    }

    public synchronized int clear(String scope) {
        List<MemoryEntry> before = entries(scope);
        NPath file = file(scope);
        if (file.exists()) file.delete();
        return before.size();
    }

    public List<MemoryMatch> search(String scope, boolean includeProject, String query, int topK) {
        requireEmbedder();
        if (query == null || query.isBlank() || topK <= 0) return new ArrayList<>();
        float[] qv = embedder.embed(query);
        List<MemoryMatch> matches = new ArrayList<>();
        collectMatches(scope, qv, matches);
        if (includeProject && !"project".equals(scope)) collectMatches("project", qv, matches);
        matches.sort((a, b) -> Double.compare(b.score(), a.score()));
        return matches.size() <= topK ? matches : new ArrayList<>(matches.subList(0, topK));
    }

    private void collectMatches(String scope, float[] qv, List<MemoryMatch> into) {
        for (MemoryEntry e : entries(scope)) {
            float[] ev = embedder.embed(e.text());
            double score = cosine(qv, ev);
            if (score > 0) into.add(new MemoryMatch(e, scope, score));
        }
    }

    private void save(String scope, List<MemoryEntry> entries) {
        NArrayElementBuilder arr = NElement.ofArrayBuilder();
        for (MemoryEntry e : entries) {
            NObjectElementBuilder o = NObjectElementBuilder.of()
                    .set("id", e.id())
                    .set("text", e.text())
                    .set("source", e.source())
                    .set("createdAt", e.createdAt().toString());
            arr.add(o.build());
        }
        NElement de = NObjectElementBuilder.of().set("entries", arr.build()).build();
        file(scope).mkParentDirs().writeString(NElementWriter.ofTson().formatPlain(de) + "\n");
    }

    private void requireEmbedder() {
        if (embedder == null) {
            throw new IllegalStateException(
                    "no embedding provider configured (naru.memory.embedding is disabled)");
        }
    }

    private static double cosine(float[] a, float[] b) {
        int n = Math.min(a.length, b.length);
        double dot = 0, na = 0, nb = 0;
        for (int i = 0; i < n; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        if (na == 0 || nb == 0) return 0;
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }
}
