package net.thevpc.naru.ext.tools.web;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.registry.NaruConfigKey;
import net.thevpc.naru.api.registry.NaruConfigKeyProvider;

import java.util.List;

/** Configuration keys read by the configurable web-search backends. */
public class NaruWebConfigKeysProvider implements NaruConfigKeyProvider {

    @Override
    public String name() {
        return "web";
    }

    @Override
    public List<NaruConfigKey> configKeys(NaruSession session) {
        return List.of(
                NaruConfigKey.of(WebSearchProviders.PROVIDER_KEY,
                        "web search provider: duckduckgo, google, brave, tavily, or searxng")
                        .withValues("duckduckgo", "google", "brave", "tavily", "searxng"),
                NaruConfigKey.of(WebSearchProviders.MAX_RESULTS_KEY,
                        "maximum results requested from the configured web search provider"),
                NaruConfigKey.of(WebSearchProviders.TIMEOUT_KEY,
                        "seconds allowed for a web search request"),
                NaruConfigKey.of(WebSearchProviders.GOOGLE_KEY,
                        "Google Programmable Search API key"),
                NaruConfigKey.of(WebSearchProviders.GOOGLE_CX,
                        "Google Programmable Search engine id (cx)"),
                NaruConfigKey.of(WebSearchProviders.BRAVE_KEY,
                        "Brave Search API subscription token"),
                NaruConfigKey.of(WebSearchProviders.TAVILY_KEY,
                        "Tavily Search API key"),
                NaruConfigKey.of(WebSearchProviders.SEARX_URL,
                        "SearXNG instance search URL, e.g. https://searx.example/search"),
                NaruConfigKey.of("naru.browser.backend",
                        "browser automation backend: auto (Chromium/CDP when available, HTTP/DOM fallback), cdp, or dom")
                        .withValues("auto", "cdp", "dom"),
                NaruConfigKey.of("naru.browser.executable",
                        "path to a Chromium/Chrome executable used by the browser tools"),
                NaruConfigKey.of("naru.browser.timeoutSeconds",
                        "timeout for browser navigation and snapshot requests"),
                NaruConfigKey.of("naru.browser.userAgent",
                        "User-Agent header used by the lightweight HTTP/DOM browser backend")
        );
    }
}
