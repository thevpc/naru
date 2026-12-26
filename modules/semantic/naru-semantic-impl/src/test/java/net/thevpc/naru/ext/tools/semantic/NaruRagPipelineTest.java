package net.thevpc.naru.ext.tools.semantic;

import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.ext.tools.semantic.embed.TfIdfEmbeddingProvider;
import net.thevpc.naru.ext.tools.semantic.pgvector.PgVectorStore;
import net.thevpc.naru.ext.tools.semantic.rag.InMemoryRagVectorStore;
import net.thevpc.naru.ext.tools.semantic.rag.PgVectorRagStore;
import net.thevpc.naru.ext.tools.semantic.rag.RagChunk;
import net.thevpc.naru.ext.tools.semantic.rag.RagHit;
import net.thevpc.naru.ext.tools.semantic.rag.RagIndex;
import net.thevpc.naru.ext.tools.semantic.rag.RagPrompt;
import net.thevpc.nuts.Nuts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

public class NaruRagPipelineTest {

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    @Test
    public void indexesChunksRetrievesWithCitationsAndReplacesOldChunks() {
        RagIndex index = RagIndex.inMemory(new TfIdfEmbeddingProvider());
        int firstChunks = index.indexDocument("doc-1", "docs/retrieval.md",
                "Retrieval augmented generation finds relevant passages and cites their source.\n\n"
                        + "The budget cap rejects a call when the project token cap is exhausted.",
                120, 20);
        assertTrue(firstChunks >= 2, "long documents split into multiple chunks: " + firstChunks);
        index.indexDocument("doc-2", "docs/cooking.md",
                "Simmer tomatoes with garlic and basil for a simple pasta sauce.", 120, 20);

        List<RagHit> hits = index.search("retrieval passages source citation", 3);
        assertFalse(hits.isEmpty());
        assertEquals("doc-1", hits.get(0).chunk().documentId());
        assertTrue(hits.get(0).chunk().source().contains("retrieval.md"));
        assertTrue(hits.get(0).score() > 0);

        RagPrompt prompt = index.augment("You are a grounded assistant.", "How does retrieval cite sources?", 2);
        assertEquals(2, prompt.messages().size());
        assertEquals(NaruMessage.system(prompt.messages().get(0).getFilteredContent()).getRole(),
                prompt.messages().get(0).getRole());
        assertTrue(prompt.messages().get(0).getFilteredContent().contains("Retrieved context"));
        assertTrue(prompt.messages().get(0).getFilteredContent().contains("[1] docs/retrieval.md"));
        assertTrue(prompt.context().contains("usage") || prompt.context().contains("source")
                || prompt.context().contains("generation"), prompt.context());

        // re-index same document shorter: old tail chunks must be gone
        int replaced = index.indexDocument("doc-1", "docs/retrieval.md", "Short replacement text.", 120, 20);
        assertEquals(1, replaced);
        assertEquals(2, index.store().size(), "one chunk for each of the two documents");
        assertTrue(index.search("budget token exhaust", 5).stream()
                .noneMatch(h -> h.chunk().documentId().equals("doc-1") && h.score() > 0.2
                        && h.chunk().text().contains("budget")));
        index.deleteDocument("doc-2");
        assertEquals(1, index.store().size());
        index.clear();
        assertEquals(0, index.store().size());
    }

    @Test
    public void pgVectorLiteralValidationAndRagAdapterSql() throws Exception {
        assertEquals("[1.0,-2.5,0.25]", PgVectorStore.toVectorLiteral(new float[]{1f, -2.5f, 0.25f}, 3));
        assertThrows(IllegalArgumentException.class,
                () -> PgVectorStore.toVectorLiteral(new float[]{1f}, 3));
        assertThrows(IllegalArgumentException.class,
                () -> new PgVectorStore((DataSource) null, "memory", 3));
        assertThrows(IllegalArgumentException.class,
                () -> new PgVectorStore(fakeDataSource(new AtomicInteger(), null), "bad;drop", 3));

        List<String> sql = new ArrayList<>();
        DataSource ds = fakeDataSource(new AtomicInteger(), sql);
        PgVectorStore pg = new PgVectorStore(ds, "naru_memory", 3);
        assertTrue(pg.schemaSql().contains("embedding vector(3)"), pg.schemaSql());
        assertTrue(pg.indexSql().contains("hnsw"), pg.indexSql());
        PgVectorRagStore store = new PgVectorRagStore(pg);
        assertEquals("pgvector", store.name());
        store.upsert(new RagChunk("doc#0", "doc", "doc.md", 0, "hello"), new float[]{1f, 0f, 0f});
        store.deleteDocument("doc");
        assertTrue(sql.stream().anyMatch(s -> s.contains("INSERT INTO naru_memory") && s.contains("?::vector")), sql.toString());
        assertTrue(sql.stream().anyMatch(s -> s.contains("DELETE FROM naru_memory") && s.contains("documentId")), sql.toString());
    }

    private static DataSource fakeDataSource(AtomicInteger calls, List<String> sqlOut) {
        return (DataSource) Proxy.newProxyInstance(NaruRagPipelineTest.class.getClassLoader(),
                new Class<?>[]{DataSource.class}, (p, m, a) -> {
                    if (!"getConnection".equals(m.getName())) return null;
                    return fakeConnection(calls, sqlOut == null ? new ArrayList<>() : sqlOut);
                });
    }

    private static Connection fakeConnection(AtomicInteger calls, List<String> sqlOut) {
        return (Connection) Proxy.newProxyInstance(NaruRagPipelineTest.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (p, m, a) -> {
                    switch (m.getName()) {
                        case "createStatement":
                            return Proxy.newProxyInstance(NaruRagPipelineTest.class.getClassLoader(),
                                    new Class<?>[]{Statement.class}, (sp, sm, sa) -> {
                                        if (sm.getName().startsWith("execute") && sa != null && sa.length > 0) {
                                            sqlOut.add(String.valueOf(sa[0]));
                                        }
                                        return sm.getName().equals("executeQuery") ? emptyResultSet() : 0;
                                    });
                        case "prepareStatement":
                            String sql = String.valueOf(a[0]);
                            sqlOut.add(sql);
                            return Proxy.newProxyInstance(NaruRagPipelineTest.class.getClassLoader(),
                                    new Class<?>[]{PreparedStatement.class}, (pp, pm, pa) -> {
                                        if (pm.getName().equals("executeQuery")) return emptyResultSet();
                                        if (pm.getName().equals("executeUpdate")) { calls.incrementAndGet(); return 1; }
                                        return null;
                                    });
                        case "close":
                            return null;
                        default:
                            return null;
                    }
                });
    }

    private static ResultSet emptyResultSet() {
        return (ResultSet) Proxy.newProxyInstance(NaruRagPipelineTest.class.getClassLoader(),
                new Class<?>[]{ResultSet.class}, (p, m, a) -> switch (m.getName()) {
                    case "next" -> false;
                    case "close" -> null;
                    default -> null;
                });
    }
}
