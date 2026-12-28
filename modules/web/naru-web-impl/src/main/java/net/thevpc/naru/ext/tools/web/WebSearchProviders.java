package net.thevpc.naru.ext.tools.web;

import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NElementWriter;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.util.NBlankable;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Configurable web-search backends for the {@code web_search} tool.
 *
 * <p>Selected with {@code naru.web.search.provider}: {@code duckduckgo} (default),
 * {@code google}, {@code brave}, {@code tavily}, or {@code searxng}. Credentials and
 * endpoint options live under {@code naru.web.search.*}; see
 * {@link NaruWebConfigKeysProvider}. The access policy is checked against the endpoint
 * actually used, not only against the default DuckDuckGo URL.
 */
final class WebSearchProviders {

    static final String PROVIDER_KEY = "naru.web.search.provider";
    static final String MAX_RESULTS_KEY = "naru.web.search.maxResults";
    static final String TIMEOUT_KEY = "naru.web.search.timeoutSeconds";
    static final String GOOGLE_KEY = "naru.web.search.google.apiKey";
    static final String GOOGLE_CX = "naru.web.search.google.cx";
    static final String BRAVE_KEY = "naru.web.search.brave.apiKey";
    static final String TAVILY_KEY = "naru.web.search.tavily.apiKey";
    static final String SEARX_URL = "naru.web.search.searxng.url";

    static final String DUCKDUCKGO_ENDPOINT = "https://api.duckduckgo.com/";
    static final String GOOGLE_ENDPOINT = "https://www.googleapis.com/customsearch/v1";
    static final String BRAVE_ENDPOINT = "https://api.search.brave.com/res/v1/web/search";
    static final String TAVILY_ENDPOINT = "https://api.tavily.com/search";

    private WebSearchProviders() {
    }

    static String provider(NaruTask task) {
        String p = firstString(task, PROVIDER_KEY, "websearch.provider", null);
        if (NBlankable.isBlank(p)) {
            return "duckduckgo";
        }
        String n = p.trim().toLowerCase(Locale.ROOT);
        return switch (n) {
            case "ddg", "duck", "duckduckgo" -> "duckduckgo";
            case "google", "google-cse" -> "google";
            case "brave" -> "brave";
            case "tavily" -> "tavily";
            case "searx", "searxng" -> "searxng";
            default -> "duckduckgo";
        };
    }

    static int maxResults(NaruTask task) {
        int n = NaruTaskConfig.getIntInRange(task, MAX_RESULTS_KEY, 5, 1, 20);
        return n;
    }

    static int timeoutSeconds(NaruTask task) {
        return NaruTaskConfig.getPositiveInt(task, TIMEOUT_KEY, 30);
    }

    static String endpointFor(NaruTask task) {
        String provider = provider(task);
        if ("searxng".equals(provider)) {
            return searxBaseUrl(task);
        }
        return switch (provider) {
            case "google" -> GOOGLE_ENDPOINT;
            case "brave" -> BRAVE_ENDPOINT;
            case "tavily" -> TAVILY_ENDPOINT;
            default -> DUCKDUCKGO_ENDPOINT;
        };
    }

    /** Search using the configured provider. Returns model-readable text (or an Error string). */
    static String search(NaruTask task, String query) {
        if (NBlankable.isBlank(query)) {
            return "Error: query is required";
        }
        String provider = provider(task);
        try {
            return switch (provider) {
                case "google" -> searchGoogle(task, query);
                case "brave" -> searchBrave(task, query);
                case "tavily" -> searchTavily(task, query);
                case "searxng" -> searchSearxng(task, query);
                default -> searchDuckDuckGo(task, query);
            };
        } catch (AccessDeniedSearch denied) {
            return denied.getMessage();
        } catch (Exception e) {
            return "Error searching the web with " + provider + ": " + e.getMessage();
        }
    }

    private static String searchDuckDuckGo(NaruTask task, String query) throws Exception {
        String url = DUCKDUCKGO_ENDPOINT
                + "?q=" + enc(query)
                + "&format=json&no_html=1";
        String json = httpGet(task, url, null, null);
        return WebToolHelper.extractTextFromDDGResponse(json);
    }

    private static String searchGoogle(NaruTask task, String query) throws Exception {
        String key = firstString(task, GOOGLE_KEY, "websearch.google.apikey", null);
        String cx = firstString(task, GOOGLE_CX, "websearch.google.cx", null);
        if (NBlankable.isBlank(key) || NBlankable.isBlank(cx)) {
            return "Error: Google web search requires naru.web.search.google.apiKey and naru.web.search.google.cx";
        }
        String url = GOOGLE_ENDPOINT + "?key=" + enc(key) + "&cx=" + enc(cx)
                + "&q=" + enc(query) + "&num=" + maxResults(task);
        return parseGoogleJson(httpGet(task, url, null, null));
    }

    private static String searchBrave(NaruTask task, String query) throws Exception {
        String key = firstString(task, BRAVE_KEY, null, null);
        if (NBlankable.isBlank(key)) {
            return "Error: Brave web search requires naru.web.search.brave.apiKey";
        }
        String url = BRAVE_ENDPOINT + "?q=" + enc(query) + "&count=" + maxResults(task);
        return parseBraveJson(httpGet(task, url,
                new String[]{"X-Subscription-Token", key.trim()}, null));
    }

    private static String searchTavily(NaruTask task, String query) throws Exception {
        String key = firstString(task, TAVILY_KEY, null, null);
        if (NBlankable.isBlank(key)) {
            return "Error: Tavily web search requires naru.web.search.tavily.apiKey";
        }
        NObjectElement body = NElement.ofObjectBuilder()
                .set("api_key", key.trim())
                .set("query", query)
                .set("max_results", maxResults(task))
                .set("search_depth", "basic")
                .build();
        String jsonBody = NElementWriter.ofJson().formatPlain(body);
        return parseTavilyJson(httpPost(task, TAVILY_ENDPOINT, jsonBody,
                new String[]{"Authorization", "Bearer " + key.trim()}));
    }

    private static String searchSearxng(NaruTask task, String query) throws Exception {
        String base = searxBaseUrl(task);
        if (NBlankable.isBlank(base)) {
            return "Error: SearXNG web search requires naru.web.search.searxng.url";
        }
        String url = base + (base.contains("?") ? "&" : "?") + "format=json&q=" + enc(query);
        try {
            return parseSearxJson(httpGet(task, url, null, null), maxResults(task));
        } catch (Exception e) {
            // Some instances disable JSON; fall back to their HTML results page and strip tags.
            String html = httpGet(task, base + (base.contains("?") ? "&" : "?") + "q=" + enc(query), null, null);
            String text = WebToolHelper.htmlToMarkdown(html);
            return text.length() > 8000 ? text.substring(0, 8000) : text;
        }
    }

    private static String searxBaseUrl(NaruTask task) {
        String u = firstString(task, SEARX_URL, null, null);
        if (NBlankable.isBlank(u)) return "";
        return u.trim();
    }

    private static String httpGet(NaruTask task, String url, String[] header, String ignored) throws Exception {
        HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(timeoutSeconds(task)))
                .header("Accept", "application/json, text/html;q=0.9")
                .header("User-Agent", "naru/1.2")
                .GET();
        if (header != null) rb.header(header[0], header[1]);
        return send(task, rb.build(), url);
    }

    private static String httpPost(NaruTask task, String url, String body, String[] header) throws Exception {
        HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(timeoutSeconds(task)))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("User-Agent", "naru/1.2")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (header != null) rb.header(header[0], header[1]);
        return send(task, rb.build(), url);
    }

    private static String send(NaruTask task, HttpRequest request, String url) throws Exception {
        String endpoint = endpointFor(task);
        String denied = WebToolHelper.deny(task, NBlankable.isBlank(endpoint) ? url : endpoint);
        if (denied != null) {
            throw new AccessDeniedSearch(denied);
        }
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(timeoutSeconds(task), 15)))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("HTTP " + response.statusCode());
        }
        return response.body() == null ? "" : response.body();
    }

    static final class AccessDeniedSearch extends Exception {
        AccessDeniedSearch(String message) {
            super(message);
        }
    }

    // ── response parsers (package-visible for tests) ───────────────────────

    static String parseGoogleJson(String json) {
        return parseItems(json, "items", "title", "link", "snippet");
    }

    static String parseBraveJson(String json) {
        NObjectElement root = root(json);
        if (root == null) return "";
        NElement web = root.get("web").orNull();
        NObjectElement webObj = web == null ? null : web.asObject().orNull();
        if (webObj == null) return "";
        NElement results = webObj.get("results").orNull();
        if (results == null || !results.isAnyArray()) return "";
        List<String> lines = new ArrayList<>();
        for (NElement item : results.asArray().get()) {
            NObjectElement o = item.asObject().orNull();
            if (o == null) continue;
            lines.add(formatHit(o.getStringValue("title").orNull(),
                    o.getStringValue("url").orNull(),
                    o.getStringValue("description").orNull()));
        }
        return String.join("\n", lines).trim();
    }

    static String parseTavilyJson(String json) {
        NObjectElement root = root(json);
        if (root == null) return "";
        String answer = root.getStringValue("answer").orNull();
        String results = parseItems(json, "results", "title", "url", "content");
        if (!NBlankable.isBlank(answer)) {
            return ("Answer: " + answer.trim() + (results.isBlank() ? "" : "\n\nResults:\n" + results)).trim();
        }
        return results;
    }

    static String parseSearxJson(String json, int maxResults) {
        NObjectElement root = root(json);
        if (root == null) return "";
        NElement results = root.get("results").orNull();
        if (results == null || !results.isAnyArray()) return "";
        List<String> lines = new ArrayList<>();
        for (NElement item : results.asArray().get()) {
            if (lines.size() >= maxResults) break;
            NObjectElement o = item.asObject().orNull();
            if (o == null) continue;
            lines.add(formatHit(o.getStringValue("title").orNull(),
                    o.getStringValue("url").orNull(),
                    o.getStringValue("content").orNull()));
        }
        return String.join("\n", lines).trim();
    }

    private static String parseItems(String json, String arrayKey,
                                     String titleKey, String urlKey, String snippetKey) {
        NObjectElement root = root(json);
        if (root == null) return "";
        NElement arr = root.get(arrayKey).orNull();
        if (arr == null || !arr.isAnyArray()) return "";
        List<String> lines = new ArrayList<>();
        for (NElement item : arr.asArray().get()) {
            NObjectElement o = item.asObject().orNull();
            if (o == null) continue;
            lines.add(formatHit(o.getStringValue(titleKey).orNull(),
                    o.getStringValue(urlKey).orNull(),
                    o.getStringValue(snippetKey).orNull()));
        }
        return String.join("\n", lines).trim();
    }

    private static String formatHit(String title, String url, String snippet) {
        StringBuilder sb = new StringBuilder();
        if (!NBlankable.isBlank(title)) sb.append(title.trim());
        if (!NBlankable.isBlank(url)) {
            if (sb.length() > 0) sb.append("\n");
            sb.append("  ").append(url.trim());
        }
        if (!NBlankable.isBlank(snippet)) {
            if (sb.length() > 0) sb.append("\n");
            String s = snippet.replaceAll("\\s+", " ").trim();
            if (s.length() > 500) s = s.substring(0, 500) + "…";
            sb.append("  ").append(s);
        }
        return sb.toString();
    }

    private static NObjectElement root(String json) {
        if (NBlankable.isBlank(json)) return null;
        try {
            NElement e = NElementReader.ofJson().read(json);
            return e == null ? null : e.asObject().orNull();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String firstString(NaruTask task, String key, String fallbackKey, String def) {
        if (task == null) return def;
        NElement v = NaruTaskConfig.find(task, key).orNull();
        if (v == null && fallbackKey != null && !fallbackKey.equals(key)) {
            v = NaruTaskConfig.find(task, fallbackKey).orNull();
        }
        String s = v == null ? null : NaruTaskConfig.toText(v);
        return NBlankable.isBlank(s) ? def : s;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }
}
