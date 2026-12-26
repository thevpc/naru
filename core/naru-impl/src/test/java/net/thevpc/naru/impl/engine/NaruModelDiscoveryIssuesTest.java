package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.model.AbstractNaruModelProvider;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruModelKey;
import net.thevpc.naru.api.model.NaruModelProtocol;
import net.thevpc.naru.api.registry.NaruModelDiscoveryIssue;
import net.thevpc.naru.impl.registry.NaruRegistryImpl;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.util.NOptional;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

public class NaruModelDiscoveryIssuesTest {
    @BeforeAll
    static void boot() {
        Nuts.require();
    }

    private static AbstractNaruModelProvider provider(String name, List<String> ids, String status) {
        return new AbstractNaruModelProvider(name, new String[0]) {
            @Override
            public NOptional<NaruModelProtocol> getProtocol(
                    net.thevpc.naru.api.model.NaruModelConfig model, NaruModelContext context) {
                return NOptional.ofNamedEmpty("test");
            }

            @Override
            public List<String> findModelIds(NaruModelContext context) {
                return ids;
            }

            @Override
            public String statusMessage(NaruModelContext context) {
                return status;
            }
        };
    }

    @Test
    public void reportsThrownDiscoveryFailureEmptyStatusAndDisabledProviders() {
        NaruRegistryImpl registry = new NaruRegistryImpl(null, null, null, null, null, null);
        registry.registerModelProvider(new AbstractNaruModelProvider("broken", new String[0]) {
            @Override
            public NOptional<NaruModelProtocol> getProtocol(
                    net.thevpc.naru.api.model.NaruModelConfig model, NaruModelContext context) {
                return NOptional.ofNamedEmpty("test");
            }

            @Override
            public List<String> findModelIds(NaruModelContext context) {
                throw new IllegalStateException("HTTP 503 upstream");
            }
        });
        registry.registerModelProvider(provider("empty", List.of(), "API key not set"));
        AbstractNaruModelProvider off = provider("off", List.of("m1"), null);
        off.setEnabled(false);
        registry.registerModelProvider(off);
        registry.registerModelProvider(provider("good", List.of("m1"), null));

        List<NaruModelKey> keys = registry.modelsKeys(null);
        assertEquals(List.of(new NaruModelKey("good", "m1")), keys);

        List<NaruModelDiscoveryIssue> issues = registry.modelDiscoveryIssues(null);
        Map<String, NaruModelDiscoveryIssue> byProvider = issues.stream()
                .collect(Collectors.toMap(NaruModelDiscoveryIssue::provider, x -> x));
        assertEquals(3, byProvider.size(), issues.toString());

        assertEquals(NaruModelDiscoveryIssue.Kind.FAILED, byProvider.get("broken").kind());
        assertTrue(byProvider.get("broken").message().contains("HTTP 503 upstream"),
                byProvider.get("broken").toString());
        assertEquals(NaruModelDiscoveryIssue.Kind.EMPTY, byProvider.get("empty").kind());
        assertEquals("API key not set", byProvider.get("empty").message());
        assertEquals(NaruModelDiscoveryIssue.Kind.DISABLED, byProvider.get("off").kind());
        assertTrue(byProvider.get("off").message().contains("enabled=false"));
        assertFalse(byProvider.containsKey("good"));
        assertEquals("broken [failed]", byProvider.get("broken").describe().substring(0,
                "broken [failed]".length()));
        assertNotNull(byProvider.get("broken").toElement());
    }

    @Test
    public void reportsDeclaredModelFilterThatDroppedEveryDiscoveredModel() {
        NaruRegistryImpl registry = new NaruRegistryImpl(null, null, null, null, null, null);
        AbstractNaruModelProvider p = provider("pinned", List.of("real-a", "real-b"), null);
        p.setParam("model", "ghost");
        registry.registerModelProvider(p);

        List<NaruModelKey> keys = registry.modelsKeys(null);
        assertTrue(keys.isEmpty(), keys.toString());
        List<NaruModelDiscoveryIssue> issues = registry.modelDiscoveryIssues(null);
        assertEquals(1, issues.size(), issues.toString());
        assertEquals(NaruModelDiscoveryIssue.Kind.FILTERED, issues.get(0).kind());
        assertTrue(issues.get(0).message().contains("ghost"), issues.get(0).toString());
    }
}
