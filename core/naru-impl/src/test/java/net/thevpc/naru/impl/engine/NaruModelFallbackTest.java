package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.*;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.util.NOptional;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

public class NaruModelFallbackTest {

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    private static NaruSession session() {
        NPath dir = NPath.ofTempFolder("naru-model-fallback-" + System.nanoTime());
        NaruWorkspace ws = NaruWorkspace.of();
        ws.projectDirectory(dir);
        return ws.newSession()
                .sessionDir(dir)
                .interaction(null)
                .configureDefaults(false)
                .sessionListener(null)
                .directiveFilter(null)
                .toolFilter(null)
                .tagFilter(null)
                .build();
    }

    private static final class FakeProvider implements NaruModelProvider {
        final String name;
        final List<String> models;
        final Map<String, Function<NaruModelRequest, NaruResponse>> behavior;
        int calls;

        FakeProvider(String name, List<String> models,
                     Map<String, Function<NaruModelRequest, NaruResponse>> behavior) {
            this.name = name;
            this.models = models;
            this.behavior = behavior;
        }

        @Override public String name() { return name; }
        @Override public NOptional<String> apiKey(NaruModelContext context) { return NOptional.ofEmpty(); }
        @Override public List<String> findModelIds(NaruModelContext context) { return new ArrayList<>(models); }

        @Override
        public NOptional<NaruModelProtocol> getProtocol(NaruModelConfig model, NaruModelContext context) {
            return NOptional.of(new NaruModelProtocol() {
                @Override public NaruModelCapabilities getCapabilities() {
                    return new NaruModelCapabilities() {
                        @Override public long contextLength() { return 4096; }
                        @Override public boolean isVision() { return false; }
                        @Override public boolean isTools() { return true; }
                        @Override public boolean isEmbedding() { return false; }
                        @Override public boolean isTextOnly() { return false; }
                        @Override public boolean isFree() { return true; }
                        @Override public boolean isLocal() { return true; }
                        @Override public Set<String> keys() { return Set.of("tools", "local"); }
                        @Override public NElement toElement() { return NElement.ofObjectBuilder().build(); }
                    };
                }
                @Override public String providerName() { return name; }
                @Override public NaruResponse chat(NaruModelRequest request, NaruModelContext context) {
                    calls++;
                    Function<NaruModelRequest, NaruResponse> f = behavior.get(model.model());
                    return f == null ? null : f.apply(request);
                }
            });
        }

        @Override public void setParam(String name, String value) { }
        @Override public NOptional<String> getParam(String name) { return NOptional.ofEmpty(); }
        @Override public Set<String> getParamNames() { return Set.of(); }
        @Override public boolean isEnabled() { return true; }
        @Override public void setEnabled(boolean enabled) { }
    }

    private static NaruModelRequest request() {
        return new NaruModelRequest(List.of(NaruMessage.user("hi")), List.of(), new HashMap<>());
    }

    @Test
    public void retryableFailureFallsBackAndRecordsWhichModelAnswered() {
        NaruSession s = session();
        FakeProvider p = new FakeProvider("route", List.of("primary", "backup"), Map.of(
                "primary", r -> { throw new NaruModelRetryableException("503 temporarily overloaded"); },
                "backup", r -> { NaruResponse ok = new NaruResponse(); ok.setMessage(NaruMessage.assistant("from backup")); return ok; }));
        s.registry().registerModelProvider(p);
        NaruTask task = s.newTask(NaruTaskSpec.of());
        task.model(new NaruModelConfig("route", "primary"));
        task.setTaskEnv(NaruModelRouter.FALLBACKS_KEY, NElement.ofString("route/backup"));

        NaruResponse r = task.chat(task.model(), request());
        assertEquals("from backup", r.getMessage().getFilteredContent());
        assertEquals(2, p.calls);
        assertTrue(task.history().stream().anyMatch(m -> m.getFilteredContent() != null
                && m.getFilteredContent().contains("falling back to route/backup")), task.history().toString());
        assertTrue(task.history().stream().anyMatch(m -> m.getFilteredContent() != null
                && m.getFilteredContent().contains("using route/backup")), task.history().toString());
    }

    @Test
    public void nonRetryableFailureDoesNotTryFallback() {
        NaruSession s = session();
        FakeProvider p = new FakeProvider("route", List.of("primary", "backup"), Map.of(
                "primary", r -> { throw new RuntimeException("permission denied: model"); },
                "backup", r -> { NaruResponse ok = new NaruResponse(); ok.setMessage(NaruMessage.assistant("wrong")); return ok; }));
        s.registry().registerModelProvider(p);
        NaruTask task = s.newTask(NaruTaskSpec.of());
        task.model(new NaruModelConfig("route", "primary"));
        task.setTaskEnv(NaruModelRouter.FALLBACKS_KEY, NElement.ofString("route/backup"));

        assertThrows(RuntimeException.class, () -> task.chat(task.model(), request()));
        assertEquals(1, p.calls);
    }

    @Test
    public void exhaustedFallbackChainReportsLastFailure() {
        NaruSession s = session();
        FakeProvider p = new FakeProvider("route", List.of("a", "b"), Map.of(
                "a", r -> { throw new NaruModelRetryableException("503 a"); },
                "b", r -> { throw new NaruModelRetryableException("503 b"); }));
        s.registry().registerModelProvider(p);
        NaruTask task = s.newTask(NaruTaskSpec.of());
        task.model(new NaruModelConfig("route", "a"));
        task.setTaskEnv(NaruModelRouter.FALLBACKS_KEY, NElement.ofString("route/b"));

        RuntimeException ex = assertThrows(RuntimeException.class, () -> task.chat(task.model(), request()));
        assertTrue(ex.getMessage().contains("503 b"), ex.getMessage());
        assertEquals(2, p.calls);
    }

    @Test
    public void catalogSnapshotCarriesCapabilitiesAndBuildsRouteVisibility() {
        NaruSession s = session();
        s.registry().registerModelProvider(new FakeProvider("route", List.of("one"), Map.of()));
        List<NaruModelCapabilityCatalog.Entry> entries = NaruModelCapabilityCatalog.snapshot(s, true);
        assertEquals(1, entries.size());
        NaruModelCapabilityCatalog.Entry e = entries.get(0);
        assertEquals("route", e.provider());
        assertEquals("one", e.model());
        assertEquals(4096, e.contextLength());
        assertTrue(e.tools() && e.free() && e.local());
        NaruModelCapabilityCatalog.invalidate(s);

        NaruTask task = s.newTask(NaruTaskSpec.of());
        task.model(new NaruModelConfig("route", "one"));
        task.setTaskEnv(NaruModelRouter.FALLBACKS_KEY, NElement.ofArrayBuilder()
                .add(NElement.ofString("route/two")).add(NElement.ofString("route/three")).build());
        assertEquals(List.of("route/one", "route/two", "route/three"),
                NaruModelRouter.candidates(task, task.model()).stream().map(x -> x.key().toString()).toList());
        assertTrue(NaruModelRouter.isRetryable(new NaruModelRetryableException("429 rate limit")));
        assertFalse(NaruModelRouter.isRetryable(new RuntimeException("budget cap 'x' exceeded")));
    }
}
