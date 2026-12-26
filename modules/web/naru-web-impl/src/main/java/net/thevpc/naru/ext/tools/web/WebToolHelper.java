package net.thevpc.naru.ext.tools.web;

import net.thevpc.naru.api.access.NaruAccessDecision;
import net.thevpc.naru.api.access.NaruAccessGuard;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruResource;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.elem.NArrayElement;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.net.NHttpClient;
import net.thevpc.nuts.net.NHttpResponse;
import net.thevpc.nuts.time.NDuration;
import net.thevpc.nuts.util.NBlankable;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class WebToolHelper {

    /** The DuckDuckGo endpoint {@link #searchWeb} talks to, named so the guard can name it. */
    public static final String SEARCH_URL = "https://api.duckduckgo.com/";

    public static String searchWeb(NaruTask task, String query) {
        if (NBlankable.isBlank(query)) {
            return "Error: query is required";
        }
        // checked against the endpoint actually called: when the search moved to the API endpoint
        // the check was left behind, and a policy denying the fetch no longer stopped a search
        String denied = deny(task, SEARCH_URL);
        if (denied != null) {
            return denied;
        }

        // Still use the API endpoint to avoid CAPTCHA
        NHttpClient http = NHttpClient.of()
                .connectTimeout(NDuration.ofSeconds(30));

        // an unreachable endpoint is an answer the model can act on, as for a fetch: thrown, it
        // aborted the whole tool call
        String jsonContent;
        try {
            NHttpResponse response = http.GET(SEARCH_URL)
                    .parameter("q", query)
                    .parameter("format", "json")
                    .parameter("no_html", "1")
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                    .run();
            jsonContent = response.contentAsString();
        } catch (Exception e) {
            return "Error searching the web: " + e.getMessage();
        }

        // Parse and extract meaningful text from JSON
        return extractTextFromDDGResponse(jsonContent);
    }

    /**
     * Renders the relevant part of a DuckDuckGo Instant Answer JSON response.
     * Uses the Nuts JSON parser so escaped quotes, unicode and nested topic
     * groups are handled correctly; malformed input degrades to an empty answer
     * instead of aborting the tool call.
     */
    static String extractTextFromDDGResponse(String json) {
        if (NBlankable.isBlank(json)) {
            return "";
        }
        NObjectElement root;
        try {
            NElement parsed = NElementReader.ofJson().read(json);
            root = parsed == null ? null : parsed.asObject().orNull();
        } catch (RuntimeException ex) {
            return "";
        }
        if (root == null) {
            return "";
        }

        StringBuilder result = new StringBuilder();
        String heading = root.getStringValue("Heading").orNull();
        String abstractText = root.getStringValue("AbstractText").orNull();
        if (heading != null && !heading.isEmpty()) {
            result.append(heading).append("\n");
        }
        if (abstractText != null && !abstractText.isEmpty()) {
            result.append(abstractText).append("\n\n");
        }

        String relatedTopics = extractRelatedTopics(root);
        if (!NBlankable.isBlank(relatedTopics)) {
            result.append("\nRelated:\n").append(relatedTopics);
        }
        return result.toString().trim();
    }

    private static String extractRelatedTopics(NObjectElement root) {
        StringBuilder topics = new StringBuilder();
        int[] count = {0};
        NElement related = root.get("RelatedTopics").orNull();
        collectTopics(related, topics, count);
        return topics.toString();
    }

    private static void collectTopics(NElement element, StringBuilder topics, int[] count) {
        if (element == null || count[0] >= 5) {
            return;
        }
        NArrayElement array = element.asArray().orNull();
        if (array != null) {
            for (NElement child : array.children()) {
                if (count[0] >= 5) {
                    return;
                }
                collectTopics(child, topics, count);
            }
            return;
        }
        NObjectElement topic = element.asObject().orNull();
        if (topic == null) {
            return;
        }
        String url = topic.getStringValue("FirstURL").orNull();
        String text = topic.getStringValue("Text").orNull();
        if (text != null && !text.isEmpty() && url != null && !url.isEmpty()) {
            topics.append("- ").append(text).append("\n  ").append(url).append("\n");
            count[0]++;
            return;
        }
        NElement nested = topic.get("Topics").orNull();
        if (nested != null) {
            collectTopics(nested, topics, count);
        }
    }
//    public static String searchWeb(NaruTask task, String query) {
//        if (query == null) {
//            return "Error: query is required";
//        }
//        String denied = deny(task, SEARCH_URL);
//        if (denied != null) {
//            return denied;
//        }
//
//        NHttpClient http = NHttpClient.of()
//                .connectTimeout(NDuration.ofSeconds(30));
//        NHttpResponse response = http.GET(SEARCH_URL)
//                .parameter("q", query)
//                .header("User-Agent", "Mozilla/5.0")
//                .run();
//        String contentAsString = response.contentAsString();
//        String contentAsString2 = contentAsString.replaceAll("<[^>]*>", "").replace("&nbsp;", " ").replace("&amp;", "&")
//                .replace("&lt;", "<")
//                .replace("&gt;", ">")
//                .replace("&#x27;", "'");
//        List<String> sb = new ArrayList<>();
//        int maxLines = 300;
//        boolean stripped = false;
//        for (String s : contentAsString2.split("\n")) {
//            s = s.trim();
//            if (!s.isEmpty()) {
//                if (stripped) {
//                    sb.add(s);
//                } else {
//                    if (sb.size() > 3 && s.equals("Past Year") && sb.get(sb.size() - 1).equals("Past Month") && sb.get(sb.size() - 2).equals("Past Week")) {
//                        sb.clear();
//                        stripped = true;
//                    } else {
//                        sb.add(s);
//                    }
//                }
//            }
//        }
//        return sb.stream().limit(maxLines).collect(Collectors.joining("\n"));
//    }

    public static String webFetch(NaruTask task, String urlStr, String format, Integer timeoutSec) {
        if (NBlankable.isBlank(urlStr)) {
            return "Error: url is required";
        }
        String denied = deny(task, urlStr);
        if (denied != null) {
            return denied;
        }
        String fmt = (format == null || format.isBlank()) ? "markdown" : format.toLowerCase().trim();
        int tSec = (timeoutSec == null || timeoutSec <= 0) ? 30 : Math.min(timeoutSec, 120);

        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(tSec))
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build();

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(urlStr))
                    .timeout(Duration.ofSeconds(tSec))
                    .header("User-Agent", "Mozilla/5.0 (compatible; naru/1.1)")
                    .GET()
                    .build();

            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                return String.format("StatusCode: non 2xx status code (%d GET %s)", status, urlStr);
            }

            String body = response.body();
            if (body == null) {
                body = "";
            }

            switch (fmt) {
                case "html":
                    return body;
                case "text":
                    return htmlToText(body);
                case "markdown":
                default:
                    return htmlToMarkdown(body);
            }

        } catch (Exception e) {
            return "Error fetching " + urlStr + ": " + e.getMessage();
        }
    }

    /**
     * The web domain's single call into the session access policy (design hooks
     * #7/#8). Both the fetch and the search back end ask before any socket is
     * opened, so a denied URL never leaves the process.
     */
    private static String deny(NaruTask task, String url) {
        NaruResource resource = NaruResource.url(url);
        NaruAccessDecision decision = NaruAccessGuard.check(task, resource, NaruAction.FETCH);
        return decision.allowed() ? null : NaruAccessGuard.denyMessage(task, resource, NaruAction.FETCH, decision);
    }

    public static String htmlToText(String html) {
        if (html == null) return "";
        // Remove script and style tags
        String h = html.replaceAll("(?is)<script\\b[^<]*(?:(?!</script>)<[^<]*)*</script>", "");
        h = h.replaceAll("(?is)<style\\b[^<]*(?:(?!</style>)<[^<]*)*</style>", "");
        // Strip tags
        return h.replaceAll("<[^>]+>", "");
    }

    public static String htmlToMarkdown(String html) {
        if (html == null) return "";

        String title = "";
        Matcher mTitle = Pattern.compile("(?is)<title>(.*?)</title>").matcher(html);
        if (mTitle.find()) {
            title = mTitle.group(1).trim();
        }

        // Drop script and style
        String h = html.replaceAll("(?is)<script\\b[^<]*(?:(?!</script>)<[^<]*)*</script>", "");
        h = h.replaceAll("(?is)<style\\b[^<]*(?:(?!</style>)<[^<]*)*</style>", "");

        // Extract body if present
        Matcher mBody = Pattern.compile("(?is)<body[^>]*>(.*?)</body>").matcher(h);
        String body = mBody.find() ? mBody.group(1) : h;

        // Convert headings
        body = body.replaceAll("(?is)<h1[^>]*>(.*?)</h1>", "# $1\n\n");
        body = body.replaceAll("(?is)<h2[^>]*>(.*?)</h2>", "## $1\n\n");
        body = body.replaceAll("(?is)<h3[^>]*>(.*?)</h3>", "### $1\n\n");

        // Convert links <a href="...">text</a> -> [text](href)
        body = body.replaceAll("(?is)<a\\s+[^>]*href=[\"']([^\"']*)[\"'][^>]*>(.*?)</a>", "[$2]($1)");

        // Convert paragraphs
        body = body.replaceAll("(?is)<p[^>]*>(.*?)</p>", "$1\n\n");

        // Convert list items
        body = body.replaceAll("(?is)<li>(.*?)</li>", "-   $1\n");
        body = body.replaceAll("(?is)</?[uo]l[^>]*>", "\n");

        // Convert pre
        body = body.replaceAll("(?is)<pre[^>]*>(.*?)</pre>", "$1\n\n");

        // Strip any remaining tags
        body = body.replaceAll("<[^>]+>", "");

        // Format into blocks
        List<String> parts = new ArrayList<>();
        if (!title.isEmpty()) {
            parts.add(title);
        }
        for (String block : body.split("\n\n")) {
            String trimmed = block.trim();
            if (!trimmed.isEmpty()) {
                parts.add(trimmed);
            }
        }

        return String.join("\n\n", parts);
    }
}
