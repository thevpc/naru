package net.thevpc.naru.ext.tools.web;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebSearchProvidersTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    private static NaruTask task() {
        NPath dir = NPath.ofTempFolder("naru-web-provider-" + System.nanoTime());
        NaruWorkspace ws = NaruWorkspace.of();
        ws.projectDirectory(dir);
        NaruSession s = ws.newSession()
                .sessionDir(dir)
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(false)
                .build();
        return s.newTask(NaruTaskSpec.of());
    }

    @Test
    void providerDefaultsToDuckDuckGoAndReadsConfiguredProvider() {
        NaruTask t = task();
        assertEquals("duckduckgo", WebSearchProviders.provider(t));
        assertEquals(WebSearchProviders.DUCKDUCKGO_ENDPOINT, WebSearchProviders.endpointFor(t));

        t.setTaskEnv(WebSearchProviders.PROVIDER_KEY, net.thevpc.nuts.elem.NElement.of("brave"));
        assertEquals("brave", WebSearchProviders.provider(t));
        assertEquals(WebSearchProviders.BRAVE_ENDPOINT, WebSearchProviders.endpointFor(t));
    }

    @Test
    void googleBraveTavilyAndSearxResponsesRenderAsReadableHits() {
        String google = """
                {"items":[
                  {"title":"First","link":"https://a.test","snippet":"Alpha"},
                  {"title":"Second","link":"https://b.test","snippet":"Beta"}
                ]}
                """;
        String g = WebSearchProviders.parseGoogleJson(google);
        assertTrue(g.contains("First"), g);
        assertTrue(g.contains("https://a.test"), g);
        assertTrue(g.contains("Alpha"), g);

        String brave = """
                {"web":{"results":[
                  {"title":"Brave hit","url":"https://brave.test","description":"Desc"}
                ]}}
                """;
        String b = WebSearchProviders.parseBraveJson(brave);
        assertTrue(b.contains("Brave hit"), b);
        assertTrue(b.contains("https://brave.test"), b);

        String tavily = """
                {"answer":"Short answer","results":[
                  {"title":"Tavily hit","url":"https://tav.test","content":"Content"}
                ]}
                """;
        String tv = WebSearchProviders.parseTavilyJson(tavily);
        assertTrue(tv.contains("Short answer"), tv);
        assertTrue(tv.contains("Tavily hit"), tv);

        String searx = """
                {"results":[
                  {"title":"Searx hit","url":"https://searx.test","content":"Snip"}
                ]}
                """;
        String sx = WebSearchProviders.parseSearxJson(searx, 5);
        assertTrue(sx.contains("Searx hit"), sx);
        assertTrue(sx.contains("https://searx.test"), sx);
    }

    @Test
    void unconfiguredGoogleReturnsActionableErrorInsteadOfCallingNetwork() {
        NaruTask t = task();
        t.setTaskEnv(WebSearchProviders.PROVIDER_KEY, net.thevpc.nuts.elem.NElement.of("google"));
        String result = WebSearchProviders.search(t, "query");
        assertTrue(result.contains("requires naru.web.search.google.apiKey"), result);
    }
}
