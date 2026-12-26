package net.thevpc.naru.ext.tools.semantic;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.registry.NaruToolCallContext;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.ext.tools.semantic.embed.TfIdfEmbeddingProvider;
import net.thevpc.naru.ext.tools.semantic.memory.MemoryAddTool;
import net.thevpc.naru.ext.tools.semantic.memory.MemoryEntry;
import net.thevpc.naru.ext.tools.semantic.memory.MemoryMatch;
import net.thevpc.naru.ext.tools.semantic.memory.MemorySearchTool;
import net.thevpc.naru.ext.tools.semantic.memory.NaruMemoryStore;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.util.NOptional;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class NaruMemoryStoreTest {

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    private static NaruTask task(NPath root) {
        NaruSession session = (NaruSession) Proxy.newProxyInstance(NaruSession.class.getClassLoader(),
                new Class<?>[]{NaruSession.class}, (p, m, a) -> switch (m.getName()) {
                    case "agent" -> null;
                    case "sessionDir" -> root;
                    case "uuid" -> "s1";
                    case "getSessionEnv" -> NOptional.ofNamedEmpty("env");
                    default -> null;
                });
        return (NaruTask) Proxy.newProxyInstance(NaruTask.class.getClassLoader(),
                new Class<?>[]{NaruTask.class}, (p, m, a) -> switch (m.getName()) {
                    case "session" -> session;
                    case "id" -> 1L;
                    default -> null;
                });
    }

    @Test
    public void memoryPersistsRoundTripsReplacesSourceAndScopes() {
        NPath root = NPath.ofTempFolder("naru-memory-" + System.nanoTime());
        NaruMemoryStore store = new NaruMemoryStore(root.resolve(".naru/local/memory"),
                new TfIdfEmbeddingProvider());
        String id = store.add("project", "wallet timeout retry policy alpha", "docs/incident.md");
        store.add("project", "completely unrelated cooking recipe" , "docs/recipe.md");
        store.add("session-s1", "secret session onboarding phrase", "notes/session.md");

        NaruMemoryStore reopened = new NaruMemoryStore(root.resolve(".naru/local/memory"),
                new TfIdfEmbeddingProvider());
        List<MemoryMatch> hits = reopened.search("project", false, "wallet timeout", 5);
        assertTrue(hits.stream().anyMatch(m -> m.entry().id().equals(id)
                && m.entry().source().equals("docs/incident.md") && m.score() > 0), hits.toString());

        // re-index same source replaces rather than duplicates
        String sameId = reopened.add("project", "wallet timeout retry policy beta gamma delta", "docs/incident.md");
        assertTrue(sameId.equals(id));
        List<MemoryEntry> entries = reopened.entries("project");
        assertTrue(entries.size() == 2);
        assertTrue(entries.stream().anyMatch(e -> e.id().equals(id) && e.text().contains("beta")));

        // session scope stays isolated unless includeProject is requested
        List<MemoryMatch> sessionOnly = reopened.search("session-s1", false, "session onboarding", 5);
        assertTrue(sessionOnly.size() == 1 && sessionOnly.get(0).scope().equals("session-s1"), sessionOnly.toString());
        List<MemoryMatch> combined = reopened.search("session-s1", true, "wallet timeout session onboarding", 10);
        assertTrue(combined.stream().anyMatch(m -> m.scope().equals("project")), combined.toString());
        assertTrue(combined.stream().anyMatch(m -> m.scope().equals("session-s1")), combined.toString());

        int cleared = reopened.clear("project");
        assertTrue(cleared == 2);
        assertTrue(reopened.entries("project").isEmpty());
    }

    @Test
    public void disabledEmbeddingProviderFailsLoudlyInsteadOfReturningEmpty() {
        NPath root = NPath.ofTempFolder("naru-memory-none-" + System.nanoTime());
        NaruMemoryStore disabled = new NaruMemoryStore(root, null);
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> disabled.add("project", "x", null));
        assertTrue(ex.getMessage().contains("no embedding provider configured"), ex.getMessage());
        IllegalStateException ex2 = assertThrows(IllegalStateException.class,
                () -> disabled.search("project", false, "x", 3));
        assertTrue(ex2.getMessage().contains("no embedding provider configured"), ex2.getMessage());
    }

    @Test
    public void toolsAddAndReturnCitedSearchResults() {
        NPath root = NPath.ofTempFolder("naru-memory-tool-" + System.nanoTime());
        NaruTask task = task(root);
        MemoryAddTool add = new MemoryAddTool();
        String addOut = add.execute(context(task, Map.of(
                "text", NElement.ofString("project notes about caching and budget caps"),
                "source", NElement.ofString("docs/memory.md"))));
        assertTrue(addOut.startsWith("STORED mem-1"), addOut);

        MemorySearchTool search = new MemorySearchTool();
        String searchOut = search.execute(context(task, Map.of(
                "query", NElement.ofString("caching budget"),
                "top_k", NElement.of(3))));
        assertTrue(searchOut.contains("score="), searchOut);
        assertTrue(searchOut.contains("id=mem-1"), searchOut);
        assertTrue(searchOut.contains("source=docs/memory.md"), searchOut);
        assertTrue(searchOut.contains("project notes about caching"), searchOut);
    }

    private static NaruToolCallContext context(NaruTask task, Map<String, NElement> args) {
        return new NaruToolCallContext() {
            @Override public Map<String, NElement> arguments() { return args; }
            @Override public NaruTask task() { return task; }
            @Override public NOptional<NElement> arg(String name) { return NOptional.ofNamed(args.get(name), name); }
            @Override public NOptional<String> stringArg(String name) {
                NElement e = args.get(name);
                return e == null ? NOptional.ofNamedEmpty(name) : NOptional.ofNamed(e.asStringValue().orNull(), name);
            }
            @Override public NOptional<Number> numberArg(String name) { return NOptional.ofNamedEmpty(name); }
            @Override public NOptional<Integer> intArg(String name) {
                NElement e = args.get(name);
                return e == null ? NOptional.ofNamedEmpty(name) : NOptional.ofNamed(e.asIntValue().orNull(), name);
            }
            @Override public NOptional<Long> longArg(String name) { return NOptional.ofNamedEmpty(name); }
            @Override public NOptional<Boolean> booleanArg(String name) { return NOptional.ofNamedEmpty(name); }
        };
    }
}
