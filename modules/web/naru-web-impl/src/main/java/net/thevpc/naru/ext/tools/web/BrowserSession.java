package net.thevpc.naru.ext.tools.web;

import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.elem.NArrayElement;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NElementWriter;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.util.NBlankable;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.io.IOException;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * One browser automation session, shared by the {@code browser_*} tools for a NARU session.
 *
 * <p>When a Chromium/Chrome executable is available the session drives it through the
 * DevTools protocol over a WebSocket, which gives real JavaScript rendering, clicks,
 * typing and screenshots. When no browser backend is configured or available it falls
 * back to a cookie-aware HTTP/DOM browser built on jsoup: navigation, DOM snapshots,
 * links, form fields and form submission still work for server-rendered pages. Setting
 * {@code naru.browser.backend=dom} forces that lightweight backend, and {@code cdp}
 * requires the real browser.
 */
final class BrowserSession implements AutoCloseable {

    private static final int MAX_TEXT = 8_000;
    private static final int MAX_ELEMENTS = 80;
    private static final Duration COMMAND_TIMEOUT = Duration.ofSeconds(20);

    private final BrowserBackend backend;

    private BrowserSession(BrowserBackend backend) {
        this.backend = backend;
    }

    static BrowserSession create(NaruTask task) {
        String mode = NaruTaskConfig.getString(task, "naru.browser.backend", "auto")
                .trim().toLowerCase(Locale.ROOT);
        if ("dom".equals(mode) || "http".equals(mode)) {
            return new BrowserSession(new DomBackend(task));
        }
        String executable = NaruTaskConfig.getString(task, "naru.browser.executable", null);
        if ("cdp".equals(mode) || "chromium".equals(mode) || "chrome".equals(mode)) {
            CdpBackend cdp = CdpBackend.launch(executable);
            if (cdp == null) {
                throw new IllegalStateException("naru.browser.backend=" + mode
                        + " but no Chromium/Chrome executable was found"
                        + (executable == null ? "" : " (configured: " + executable + ")"));
            }
            return new BrowserSession(cdp);
        }
        CdpBackend cdp = CdpBackend.launch(executable);
        if (cdp != null) {
            return new BrowserSession(cdp);
        }
        return new BrowserSession(new DomBackend(task));
    }

    String navigate(String url) throws Exception {
        return backend.navigate(url);
    }

    String snapshot() throws Exception {
        return backend.snapshot();
    }

    String click(String selector, String text, java.util.function.Function<String, String> urlCheck) throws Exception {
        return backend.click(selector, text, urlCheck);
    }

    String type(String selector, String text, boolean submit, java.util.function.Function<String, String> urlCheck) throws Exception {
        return backend.type(selector, text, submit, urlCheck);
    }

    byte[] screenshot() throws Exception {
        return backend.screenshot();
    }

    String evaluate(String expression) throws Exception {
        return backend.evaluate(expression);
    }

    @Override
    public void close() {
        backend.close();
    }

    private interface BrowserBackend extends AutoCloseable {
        String navigate(String url) throws Exception;

        String snapshot() throws Exception;

        String click(String selector, String text, java.util.function.Function<String, String> urlCheck) throws Exception;

        String type(String selector, String text, boolean submit, java.util.function.Function<String, String> urlCheck) throws Exception;

        byte[] screenshot() throws Exception;

        default String evaluate(String expression) throws Exception {
            throw new IllegalStateException("JavaScript evaluation requires the Chromium/Chrome backend "
                    + "(install chromium or set naru.browser.executable); the DOM fallback has no JavaScript engine");
        }

        @Override
        void close();
    }

    // ── HTTP/DOM fallback ───────────────────────────────────────────────────

    private static final class DomBackend implements BrowserBackend {
        private final NaruTask task;
        private final CookieManager cookies = new CookieManager();
        private String currentUrl;
        private Document document;

        DomBackend(NaruTask task) {
            this.task = task;
        }

        private String userAgent() {
            return NaruTaskConfig.getString(task, "naru.browser.userAgent",
                    "Mozilla/5.0 (compatible; naru-browser/1.2)");
        }

        private int timeoutSeconds() {
            return NaruTaskConfig.getIntInRange(task, "naru.browser.timeoutSeconds", 30, 1, 120);
        }

        @Override
        public String navigate(String url) throws Exception {
            Connection conn = Jsoup.connect(url)
                    .userAgent(userAgent())
                    .timeout(timeoutSeconds() * 1000)
                    .followRedirects(true);
            Map<String, String> cookieHeaders = new LinkedHashMap<>();
            // jsoup runs on top of HttpURLConnection and does not share java.net.http's cookie
            // manager; we keep a small form log in cookies for the pages we drive ourselves.
            for (java.net.HttpCookie c : cookies.getCookieStore().getCookies()) {
                if (c.getName() != null && c.getValue() != null) {
                    cookieHeaders.put(c.getName(), c.getValue());
                }
            }
            if (!cookieHeaders.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (Map.Entry<String, String> e : cookieHeaders.entrySet()) {
                    if (sb.length() > 0) sb.append("; ");
                    sb.append(e.getKey()).append('=').append(e.getValue());
                }
                conn.header("Cookie", sb.toString());
            }
            Connection.Response response = conn.execute();
            swallowCookies(response.cookies());
            currentUrl = response.url().toString();
            document = response.parse();
            return snapshot();
        }

        private void swallowCookies(Map<String, String> responseCookies) {
            if (responseCookies == null) return;
            for (Map.Entry<String, String> e : responseCookies.entrySet()) {
                try {
                    java.net.HttpCookie c = new java.net.HttpCookie(e.getKey(), e.getValue());
                    cookies.getCookieStore().add(URI.create(currentUrl == null ? "http://localhost/" : currentUrl), c);
                } catch (RuntimeException ignored) {
                }
            }
        }

        @Override
        public String snapshot() {
            if (document == null) {
                return "No page loaded. Use browser_navigate with a URL first.";
            }
            return renderSnapshot(document.title(), currentUrl, document.body() == null ? "" : document.body().text(),
                    document);
        }

        @Override
        public String click(String selector, String text, java.util.function.Function<String, String> urlCheck) throws Exception {
            requirePage();
            Element target = findTarget(selector, text);
            if (target == null) {
                return "No clickable element matched"
                        + (NBlankable.isBlank(selector) ? "" : " selector '" + selector + "'")
                        + (NBlankable.isBlank(text) ? "" : " text '" + text + "'")
                        + ". Use browser_snapshot to see the available links and controls.";
            }
            Element anchor = "a".equalsIgnoreCase(target.tagName()) ? target : target.closest("a");
            if (anchor != null) {
                String href = anchor.attr("abs:href");
                if (NBlankable.isBlank(href)) href = resolveUrl(target, anchor.attr("href"));
                if (!NBlankable.isBlank(href)) {
                    String denied = urlCheck == null ? null : urlCheck.apply(href);
                    if (denied != null) return denied;
                    return navigate(href);
                }
            }
            Element form = target.closest("form");
            if (form != null) {
                return submitForm(form, urlCheck);
            }
            return "Clicked " + describe(target) + " (no navigation was triggered by this static page).\n\n" + snapshot();
        }

        private String submitForm(Element form, java.util.function.Function<String, String> urlCheck) throws Exception {
            String action = form.attr("abs:action");
            if (NBlankable.isBlank(action)) action = currentUrl;
            action = resolveUrl(form, action);
            String denied = urlCheck == null ? null : urlCheck.apply(action);
            if (denied != null) return denied;
            String method = form.attr("method").trim().toUpperCase(Locale.ROOT);
            if (method.isEmpty()) method = "GET";
            Map<String, String> fields = formFields(form);
            if ("POST".equals(method)) {
                Connection conn = Jsoup.connect(action)
                        .userAgent(userAgent())
                        .timeout(timeoutSeconds() * 1000)
                        .followRedirects(true)
                        .ignoreContentType(true);
                for (Map.Entry<String, String> e : fields.entrySet()) {
                    conn.data(e.getKey(), e.getValue());
                }
                Connection.Response response = conn.method(Connection.Method.POST).execute();
                swallowCookies(response.cookies());
                currentUrl = response.url().toString();
                if (response.contentType() != null && response.contentType().toLowerCase(Locale.ROOT).contains("html")) {
                    document = response.parse();
                    return snapshot();
                }
                String body = response.body();
                if (body.length() > MAX_TEXT) body = body.substring(0, MAX_TEXT) + "\n... [truncated]";
                document = Jsoup.parse("<html><title>" + action + "</title><body><pre>" + body + "</pre></body></html>");
                return "Submitted form to " + action + " (" + response.statusCode() + ").\n\n" + snapshot();
            }
            StringBuilder query = new StringBuilder();
            for (Map.Entry<String, String> e : fields.entrySet()) {
                if (query.length() > 0) query.append('&');
                query.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8))
                        .append('=')
                        .append(URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), StandardCharsets.UTF_8));
            }
            String next = action + (!action.contains("?") ? "?" : "&") + query;
            return navigate(next);
        }

        private Map<String, String> formFields(Element form) {
            Map<String, String> out = new LinkedHashMap<>();
            for (Element e : form.select("input, textarea, select")) {
                String name = e.attr("name");
                if (NBlankable.isBlank(name) || e.hasAttr("disabled")) continue;
                String type = e.attr("type").toLowerCase(Locale.ROOT);
                if ("submit".equals(type) || "button".equals(type) || "image".equals(type) || "file".equals(type)) continue;
                if (("checkbox".equals(type) || "radio".equals(type)) && !e.hasAttr("checked")) continue;
                String value;
                if ("textarea".equals(e.tagName())) {
                    value = e.text();
                } else if ("select".equals(e.tagName())) {
                    Element selected = e.selectFirst("option[selected]");
                    if (selected == null) selected = e.selectFirst("option");
                    value = selected == null ? "" : selected.attr("value").isEmpty()
                            ? selected.text() : selected.attr("value");
                } else {
                    value = e.hasAttr("value") ? e.attr("value") : "";
                }
                out.put(name, value);
            }
            return out;
        }

        @Override
        public String type(String selector, String text, boolean submit, java.util.function.Function<String, String> urlCheck) throws Exception {
            requirePage();
            Element target = describeTarget(selector);
            if (target == null) {
                return "No input element matched selector '" + selector + "'. Use browser_snapshot to see field selectors.";
            }
            if ("select".equals(target.tagName())) {
                for (Element option : target.select("option")) {
                    if (text.equalsIgnoreCase(option.attr("value")) || text.equalsIgnoreCase(option.text().trim())) {
                        option.attr("selected", "selected");
                        break;
                    }
                }
            } else if ("textarea".equals(target.tagName())) {
                target.text(text);
            } else {
                target.attr("value", text);
            }
            if (submit) {
                Element form = target.closest("form");
                if (form == null) {
                    return "Typed into " + describe(target) + " but it is not inside a form to submit.\n\n" + snapshot();
                }
                return submitForm(form, urlCheck);
            }
            return "Typed into " + describe(target) + ".\n\n" + snapshot();
        }

        @Override
        public byte[] screenshot() throws Exception {
            if (document == null) throw new IllegalStateException("No page loaded. Use browser_navigate first.");
            // Pure raster rendering (no Graphics2D/Toolkit) so screenshot works in headless
            // library/web deployments and never requires an X display.
            BufferedImage image = new BufferedImage(1024, 768, BufferedImage.TYPE_INT_RGB);
            int[] pixels = ((java.awt.image.DataBufferInt) image.getRaster().getDataBuffer()).getData();
            java.util.Arrays.fill(pixels, 0xFFFFFF);
            drawBitmapText(pixels, 1024, 768, document.title() == null ? "" : document.title(),
                    24, 28, 2, 0x282828);
            drawBitmapText(pixels, 1024, 768, currentUrl == null ? "" : currentUrl,
                    24, 58, 2, 0x5A5A5A);
            String body = document.body() == null ? "" : document.body().text();
            int y = 96;
            for (String paragraph : body.split("\\R")) {
                if (paragraph.isBlank()) {
                    y += 12;
                    continue;
                }
                for (String line : wrapText(paragraph, 80)) {
                    if (y > 768 - 24) break;
                    drawBitmapText(pixels, 1024, 768, line, 24, y, 2, 0x191919);
                    y += 22;
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            javax.imageio.ImageIO.write(image, "png", out);
            return out.toByteArray();
        }

        private static void drawBitmapText(int[] pixels, int width, int height, String text,
                                           int x, int y, int scale, int rgb) {
            if (text == null) return;
            int cursor = x;
            for (int i = 0; i < text.length(); i++) {
                char ch = Character.toUpperCase(text.charAt(i));
                int[] glyph = BITMAP_FONT.get(ch);
                if (glyph == null) glyph = BITMAP_FONT.get('?');
                if (glyph != null && ch != ' ') {
                    for (int row = 0; row < 7; row++) {
                        int bits = glyph[row];
                        for (int col = 0; col < 5; col++) {
                            if ((bits & (1 << (4 - col))) == 0) continue;
                            for (int dy = 0; dy < scale; dy++) {
                                int py = y + row * scale + dy;
                                if (py < 0 || py >= height) continue;
                                for (int dx = 0; dx < scale; dx++) {
                                    int px = cursor + col * scale + dx;
                                    if (px >= 0 && px < width) pixels[py * width + px] = rgb;
                                }
                            }
                        }
                    }
                }
                cursor += 6 * scale;
                if (cursor >= width) break;
            }
        }

        private static final Map<Character, int[]> BITMAP_FONT = bitmapFont();

        private static Map<Character, int[]> bitmapFont() {
            Map<Character, int[]> f = new java.util.HashMap<>();
            f.put(' ', new int[]{0, 0, 0, 0, 0, 0, 0});
            f.put('A', new int[]{0x0E, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11});
            f.put('B', new int[]{0x1E, 0x11, 0x11, 0x1E, 0x11, 0x11, 0x1E});
            f.put('C', new int[]{0x0E, 0x11, 0x10, 0x10, 0x10, 0x11, 0x0E});
            f.put('D', new int[]{0x1C, 0x12, 0x11, 0x11, 0x11, 0x12, 0x1C});
            f.put('E', new int[]{0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x1F});
            f.put('F', new int[]{0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x10});
            f.put('G', new int[]{0x0E, 0x11, 0x10, 0x17, 0x11, 0x11, 0x0E});
            f.put('H', new int[]{0x11, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11});
            f.put('I', new int[]{0x0E, 0x04, 0x04, 0x04, 0x04, 0x04, 0x0E});
            f.put('J', new int[]{0x07, 0x02, 0x02, 0x02, 0x02, 0x12, 0x0C});
            f.put('K', new int[]{0x11, 0x12, 0x14, 0x18, 0x14, 0x12, 0x11});
            f.put('L', new int[]{0x10, 0x10, 0x10, 0x10, 0x10, 0x10, 0x1F});
            f.put('M', new int[]{0x11, 0x1B, 0x15, 0x15, 0x11, 0x11, 0x11});
            f.put('N', new int[]{0x11, 0x19, 0x15, 0x13, 0x11, 0x11, 0x11});
            f.put('O', new int[]{0x0E, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E});
            f.put('P', new int[]{0x1E, 0x11, 0x11, 0x1E, 0x10, 0x10, 0x10});
            f.put('Q', new int[]{0x0E, 0x11, 0x11, 0x11, 0x15, 0x12, 0x0D});
            f.put('R', new int[]{0x1E, 0x11, 0x11, 0x1E, 0x14, 0x12, 0x11});
            f.put('S', new int[]{0x0F, 0x10, 0x10, 0x0E, 0x01, 0x01, 0x1E});
            f.put('T', new int[]{0x1F, 0x04, 0x04, 0x04, 0x04, 0x04, 0x04});
            f.put('U', new int[]{0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E});
            f.put('V', new int[]{0x11, 0x11, 0x11, 0x11, 0x11, 0x0A, 0x04});
            f.put('W', new int[]{0x11, 0x11, 0x11, 0x15, 0x15, 0x15, 0x0A});
            f.put('X', new int[]{0x11, 0x11, 0x0A, 0x04, 0x0A, 0x11, 0x11});
            f.put('Y', new int[]{0x11, 0x11, 0x0A, 0x04, 0x04, 0x04, 0x04});
            f.put('Z', new int[]{0x1F, 0x01, 0x02, 0x04, 0x08, 0x10, 0x1F});
            f.put('0', new int[]{0x0E, 0x11, 0x13, 0x15, 0x19, 0x11, 0x0E});
            f.put('1', new int[]{0x04, 0x0C, 0x04, 0x04, 0x04, 0x04, 0x0E});
            f.put('2', new int[]{0x0E, 0x11, 0x01, 0x02, 0x04, 0x08, 0x1F});
            f.put('3', new int[]{0x0E, 0x11, 0x01, 0x06, 0x01, 0x11, 0x0E});
            f.put('4', new int[]{0x02, 0x06, 0x0A, 0x12, 0x1F, 0x02, 0x02});
            f.put('5', new int[]{0x1F, 0x10, 0x1E, 0x01, 0x01, 0x11, 0x0E});
            f.put('6', new int[]{0x06, 0x08, 0x10, 0x1E, 0x11, 0x11, 0x0E});
            f.put('7', new int[]{0x1F, 0x01, 0x02, 0x04, 0x08, 0x08, 0x08});
            f.put('8', new int[]{0x0E, 0x11, 0x11, 0x0E, 0x11, 0x11, 0x0E});
            f.put('9', new int[]{0x0E, 0x11, 0x11, 0x0F, 0x01, 0x02, 0x0C});
            f.put('.', new int[]{0, 0, 0, 0, 0, 0x0C, 0x0C});
            f.put(',', new int[]{0, 0, 0, 0, 0x0C, 0x04, 0x08});
            f.put(':', new int[]{0, 0x0C, 0x0C, 0, 0x0C, 0x0C, 0});
            f.put(';', new int[]{0, 0x0C, 0x0C, 0, 0x0C, 0x04, 0x08});
            f.put('!', new int[]{0x04, 0x04, 0x04, 0x04, 0x04, 0, 0x04});
            f.put('?', new int[]{0x0E, 0x11, 0x01, 0x02, 0x04, 0, 0x04});
            f.put('-', new int[]{0, 0, 0, 0x1F, 0, 0, 0});
            f.put('_', new int[]{0, 0, 0, 0, 0, 0, 0x1F});
            f.put('/', new int[]{0x01, 0x01, 0x02, 0x04, 0x08, 0x10, 0x10});
            f.put('\\', new int[]{0x10, 0x10, 0x08, 0x04, 0x02, 0x01, 0x01});
            f.put('(', new int[]{0x02, 0x04, 0x08, 0x08, 0x08, 0x04, 0x02});
            f.put(')', new int[]{0x08, 0x04, 0x02, 0x02, 0x02, 0x04, 0x08});
            f.put('[', new int[]{0x0E, 0x08, 0x08, 0x08, 0x08, 0x08, 0x0E});
            f.put(']', new int[]{0x0E, 0x02, 0x02, 0x02, 0x02, 0x02, 0x0E});
            f.put('+', new int[]{0, 0x04, 0x04, 0x1F, 0x04, 0x04, 0});
            f.put('=', new int[]{0, 0, 0x1F, 0, 0x1F, 0, 0});
            f.put('<', new int[]{0x02, 0x04, 0x08, 0x10, 0x08, 0x04, 0x02});
            f.put('>', new int[]{0x08, 0x04, 0x02, 0x01, 0x02, 0x04, 0x08});
            f.put('\'', new int[]{0x04, 0x04, 0x08, 0, 0, 0, 0});
            f.put('"', new int[]{0x0A, 0x0A, 0x0A, 0, 0, 0, 0});
            f.put('@', new int[]{0x0E, 0x11, 0x17, 0x15, 0x17, 0x10, 0x0E});
            f.put('#', new int[]{0x0A, 0x1F, 0x0A, 0x0A, 0x1F, 0x0A, 0});
            f.put('%', new int[]{0x18, 0x19, 0x02, 0x04, 0x08, 0x13, 0x03});
            f.put('&', new int[]{0x0C, 0x12, 0x14, 0x08, 0x15, 0x12, 0x0D});
            f.put('*', new int[]{0, 0x04, 0x15, 0x0E, 0x15, 0x04, 0});
            f.put('|', new int[]{0x04, 0x04, 0x04, 0x04, 0x04, 0x04, 0x04});
            f.put('$', new int[]{0x04, 0x0F, 0x14, 0x0E, 0x05, 0x1E, 0x04});
            f.put('^', new int[]{0x04, 0x0A, 0x11, 0, 0, 0, 0});
            f.put('{', new int[]{0x02, 0x04, 0x04, 0x08, 0x04, 0x04, 0x02});
            f.put('}', new int[]{0x08, 0x04, 0x04, 0x02, 0x04, 0x04, 0x08});
            return f;
        }

        private static List<String> wrapText(String text, int maxChars) {
            List<String> lines = new ArrayList<>();
            if (text == null) return lines;
            for (String raw : text.split("\\R")) {
                String remaining = raw.trim();
                while (remaining.length() > maxChars) {
                    int cut = remaining.lastIndexOf(' ', maxChars);
                    if (cut <= 0) cut = maxChars;
                    lines.add(remaining.substring(0, cut));
                    remaining = remaining.substring(cut).trim();
                }
                lines.add(remaining);
            }
            return lines;
        }

        private void requirePage() {
            if (document == null) throw new IllegalStateException("No page loaded. Use browser_navigate first.");
        }

        private Element describeTarget(String selector) {
            if (NBlankable.isBlank(selector)) return null;
            try {
                return document.selectFirst(selector);
            } catch (RuntimeException e) {
                return null;
            }
        }

        private Element findTarget(String selector, String text) {
            if (!NBlankable.isBlank(selector)) {
                return describeTarget(selector);
            }
            if (NBlankable.isBlank(text)) return null;
            String needle = text.trim();
            Elements candidates = document.select("a, button, input[type=submit], input[type=button], [role=button], label");
            for (Element e : candidates) {
                if (visibleText(e).toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT))
                        || needle.equalsIgnoreCase(e.attr("aria-label"))
                        || needle.equalsIgnoreCase(e.attr("title"))) {
                    return e;
                }
            }
            return null;
        }

        private String resolveUrl(Element base, String href) {
            if (NBlankable.isBlank(href)) return null;
            try {
                return base.baseUri().isEmpty() || base.baseUri().startsWith("?")
                        ? URI.create(currentUrl).resolve(href).toString()
                        : URI.create(base.baseUri()).resolve(href).toString();
            } catch (RuntimeException e) {
                return href;
            }
        }

        @Override
        public void close() {
            document = null;
        }
    }

    private static String visibleText(Element e) {
        return switch (e.tagName().toLowerCase(Locale.ROOT)) {
            case "input" -> {
                String v = e.attr("value");
                yield v.isEmpty() ? e.attr("aria-label") : v;
            }
            default -> e.text();
        };
    }

    private static String describe(Element e) {
        String text = visibleText(e).trim();
        String id = e.id().isBlank() ? "" : "#" + e.id();
        String name = e.attr("name");
        return e.tagName().toLowerCase(Locale.ROOT) + id
                + (name.isBlank() ? "" : "[name=" + name + "]")
                + (text.isBlank() ? "" : " \"" + clip(text, 60) + "\"");
    }

    private static String renderSnapshot(String title, String url, String text, Document document) {
        StringBuilder sb = new StringBuilder();
        sb.append("URL: ").append(url == null ? "" : url).append('\n');
        sb.append("Title: ").append(title == null ? "" : title).append("\n\n");
        String body = text == null ? "" : text.replaceAll("[ \\t]+\\n", "\n").replaceAll("\\n{3,}", "\n\n").trim();
        if (body.length() > MAX_TEXT) body = body.substring(0, MAX_TEXT) + "\n... [page text truncated]";
        sb.append(body).append("\n\nInteractive elements:\n");
        int n = 0;
        for (Element e : document.select("a[href], button, input, textarea, select, [role=button]")) {
            if (n >= MAX_ELEMENTS) {
                sb.append("- ... more elements omitted\n");
                break;
            }
            String selector = suggestedSelector(e);
            String textValue = visibleText(e).trim();
            String extra = "";
            if ("a".equals(e.tagName()) && !e.attr("href").isBlank()) {
                extra = " -> " + e.attr("abs:href");
            } else if (e.hasAttr("type")) {
                extra = " [" + e.attr("type") + "]";
            }
            sb.append("- ").append(selector);
            if (!textValue.isBlank()) sb.append(": ").append(clip(textValue, 80));
            sb.append(extra).append('\n');
            n++;
        }
        if (n == 0) sb.append("- (none)\n");
        return sb.toString().trim();
    }

    private static String suggestedSelector(Element e) {
        String tag = e.tagName().toLowerCase(Locale.ROOT);
        if (!e.id().isBlank()) return "#" + e.id();
        String name = e.attr("name");
        if (!name.isBlank() && ("input".equals(tag) || "textarea".equals(tag) || "select".equals(tag))) {
            return tag + "[name=\"" + cssEscape(name) + "\"]";
        }
        String aria = e.attr("aria-label");
        if (!aria.isBlank()) return tag + "[aria-label=\"" + cssEscape(aria) + "\"]";
        String text = visibleText(e).trim();
        if (!text.isBlank()) return tag + ":containsOwn(\"" + cssEscape(clip(text, 40)) + "\")";
        return tag;
    }

    private static String cssEscape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    // ── Chromium DevTools protocol backend ──────────────────────────────────

    private static final class CdpBackend implements BrowserBackend {
        private final Path userDataDir;
        private final Process process;
        private final HttpClient http;
        private final int port;
        private WebSocket socket;
        private int nextId = 1;
        private final Map<Integer, CompletableFuture<NElement>> pending = new ConcurrentHashMap<>();
        private final Map<String, List<CompletableFuture<NElement>>> waiters = new ConcurrentHashMap<>();
        private final StringBuilder message = new StringBuilder();
        private String currentUrl = "about:blank";
        private String currentTitle = "";
        private String currentText = "";
        private String elementsJson = "[]";

        private CdpBackend(Path userDataDir, Process process, int port) {
            this.userDataDir = userDataDir;
            this.process = process;
            this.port = port;
            this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        }

        static CdpBackend launch(String configured) {
            String exe = NBlankable.isBlank(configured) ? findExecutable() : configured.trim();
            if (exe == null) return null;
            try {
                Path dir = Files.createTempDirectory("naru-browser-");
                List<String> cmd = new ArrayList<>(List.of(
                        exe,
                        "--headless=new",
                        "--no-sandbox",
                        "--disable-gpu",
                        "--disable-dev-shm-usage",
                        "--disable-background-networking",
                        "--disable-extensions",
                        "--no-first-run",
                        "--no-default-browser-check",
                        "--remote-debugging-port=0",
                        "--user-data-dir=" + dir,
                        "about:blank"));
                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.redirectErrorStream(true);
                Process p = pb.start();
                Thread.ofVirtual().start(() -> drain(p));
                Path portFile = dir.resolve("DevToolsActivePort");
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                int port = -1;
                while (System.nanoTime() < deadline) {
                    if (!p.isAlive()) break;
                    if (Files.isRegularFile(portFile)) {
                        List<String> lines = Files.readAllLines(portFile, StandardCharsets.UTF_8);
                        if (!lines.isEmpty()) {
                            try {
                                port = Integer.parseInt(lines.get(0).trim());
                            } catch (NumberFormatException ignored) {
                            }
                            if (port > 0) break;
                        }
                    }
                    Thread.sleep(50);
                }
                if (port <= 0) {
                    p.destroyForcibly();
                    deleteTree(dir);
                    return null;
                }
                CdpBackend backend = new CdpBackend(dir, p, port);
                try {
                    backend.connectTarget();
                    return backend;
                } catch (Exception connectError) {
                    p.destroyForcibly();
                    deleteTree(dir);
                    return null;
                }
            } catch (Exception e) {
                return null;
            }
        }

        private static void drain(Process p) {
            try (java.io.InputStream in = p.getInputStream()) {
                in.transferTo(java.io.OutputStream.nullOutputStream());
            } catch (Exception ignored) {
            }
        }

        private static String findExecutable() {
            String path = System.getenv("PATH");
            if (path == null) path = "";
            List<String> names = List.of("chromium", "chromium-browser", "google-chrome", "chrome", "microsoft-edge");
            for (String dir : path.split(java.io.File.pathSeparator)) {
                if (dir.isBlank()) continue;
                for (String name : names) {
                    Path candidate = Path.of(dir, name);
                    if (Files.isExecutable(candidate)) return candidate.toString();
                }
            }
            return null;
        }

        private void connectTarget() throws Exception {
            HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/json/list"))
                    .timeout(Duration.ofSeconds(5)).GET().build();
            HttpResponse<String> response = http.send(req, HttpResponse.BodyHandlers.ofString());
            String wsUrl = null;
            NElement root = NElementReader.ofJson().read(response.body());
            NArrayElement arr = root.asArray().orNull();
            if (arr != null) {
                for (NElement item : arr.children()) {
                    NObjectElement o = item.asObject().orNull();
                    if (o == null) continue;
                    if ("page".equals(o.getStringValue("type").orNull())) {
                        wsUrl = o.getStringValue("webSocketDebuggerUrl").orNull();
                        if (!NBlankable.isBlank(wsUrl)) break;
                    }
                }
            }
            if (NBlankable.isBlank(wsUrl)) {
                // create one explicitly
                HttpRequest create = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/json/new?about:blank"))
                        .timeout(Duration.ofSeconds(5)).PUT(HttpRequest.BodyPublishers.noBody()).build();
                HttpResponse<String> created = http.send(create, HttpResponse.BodyHandlers.ofString());
                NObjectElement o = NElementReader.ofJson().read(created.body()).asObject().orNull();
                if (o != null) wsUrl = o.getStringValue("webSocketDebuggerUrl").orNull();
            }
            if (NBlankable.isBlank(wsUrl)) throw new IllegalStateException("no page target from browser");
            socket = http.newWebSocketBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .buildAsync(URI.create(wsUrl), new WebSocket.Listener() {
                        @Override
                        public void onOpen(WebSocket webSocket) {
                            webSocket.request(1);
                        }

                        @Override
                        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                            synchronized (message) {
                                message.append(data);
                                if (last) {
                                    String raw = message.toString();
                                    message.setLength(0);
                                    handleMessage(raw);
                                }
                            }
                            webSocket.request(1);
                            return null;
                        }

                        @Override
                        public void onError(WebSocket webSocket, Throwable error) {
                            for (CompletableFuture<NElement> f : pending.values()) {
                                f.completeExceptionally(error);
                            }
                            pending.clear();
                        }
                    }).join();
            send("Page.enable", NObjectElement.ofEmpty());
            send("Runtime.enable", NObjectElement.ofEmpty());
        }

        private void handleMessage(String raw) {
            try {
                NElement parsed = NElementReader.ofJson().read(raw);
                NObjectElement o = parsed.asObject().orNull();
                if (o == null) return;
                String idText = o.getStringValue("id").orNull();
                if (idText != null) {
                    int id;
                    try {
                        id = Integer.parseInt(idText);
                    } catch (NumberFormatException e) {
                        return;
                    }
                    CompletableFuture<NElement> f = pending.remove(id);
                    if (f != null) {
                        NElement error = o.get("error").orNull();
                        if (error != null && !error.isNull()) f.completeExceptionally(
                                new IllegalStateException("CDP error: " + NElementWriter.ofJson().formatPlain(error)));
                        else f.complete(o.get("result").orNull());
                    }
                    return;
                }
                String method = o.getStringValue("method").orNull();
                if (method != null) {
                    List<CompletableFuture<NElement>> list = waiters.remove(method);
                    if (list != null) {
                        NElement params = o.get("params").orNull();
                        for (CompletableFuture<NElement> f : list) {
                            f.complete(params);
                        }
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }

        private NElement send(String method, NObjectElement params) {
            try {
                int id = nextId++;
                CompletableFuture<NElement> future = new CompletableFuture<>();
                pending.put(id, future);
                NObjectElement req = NElement.ofObjectBuilder()
                        .set("id", id)
                        .set("method", method)
                        .set("params", params == null ? NObjectElement.ofEmpty() : params)
                        .build();
                synchronized (this) {
                    socket.sendText(NElementWriter.ofJson().formatPlain(req), true).get(10, TimeUnit.SECONDS);
                }
                return future.get(COMMAND_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            } catch (Exception e) {
                Throwable cause = e instanceof java.util.concurrent.ExecutionException && e.getCause() != null ? e.getCause() : e;
                throw new IllegalStateException("browser command " + method + " failed: " + cause.getMessage(), cause);
            }
        }

        private CompletableFuture<NElement> expect(String method) {
            CompletableFuture<NElement> f = new CompletableFuture<>();
            waiters.computeIfAbsent(method, k -> new CopyOnWriteArrayList<>()).add(f);
            return f;
        }

        @Override
        public String navigate(String url) throws Exception {
            CompletableFuture<NElement> loaded = expect("Page.loadEventFired");
            send("Page.navigate", NElement.ofObjectBuilder().set("url", url).build());
            try {
                loaded.get(COMMAND_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            } catch (TimeoutException ignored) {
                // some pages never emit load; still read whatever rendered
            }
            refreshSnapshot();
            return snapshot();
        }

        private String evalString(String expression) {
            NObjectElement result = send("Runtime.evaluate", NElement.ofObjectBuilder()
                    .set("expression", expression)
                    .set("returnByValue", true)
                    .set("awaitPromise", true)
                    .build()).asObject().orNull();
            if (result == null) return null;
            NElement exception = result.get("exceptionDetails").orNull();
            if (exception != null && !exception.isNull()) {
                throw new IllegalStateException("browser script failed: " + NElementWriter.ofJson().formatPlain(exception));
            }
            NObjectElement r = result.getObject("result").orNull();
            if (r == null) return null;
            String type = r.getStringValue("type").orNull();
            if ("undefined".equals(type)) return null;
            if ("string".equals(type)) return r.getStringValue("value").orNull();
            NElement value = r.get("value").orNull();
            if (value == null || value.isNull()) return null;
            if (value.isAnyString()) return value.asStringValue().orNull();
            return NElementWriter.ofJson().formatPlain(value);
        }

        private void refreshSnapshot() {
            String json = null;
            for (int attempt = 0; attempt < 8; attempt++) {
                try {
                    json = evalString(snapshotExpression());
                } catch (RuntimeException e) {
                    json = null;
                }
                if (json != null && !json.isBlank()) break;
                try {
                    Thread.sleep(100);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (json == null) return;
            NObjectElement o = NElementReader.ofJson().read(json).asObject().orNull();
            if (o == null) return;
            currentTitle = o.getStringValue("title").orElse("");
            currentUrl = o.getStringValue("url").orElse(currentUrl);
            currentText = o.getStringValue("text").orElse("");
            NElement el = o.get("elements").orNull();
            elementsJson = el == null ? "[]" : NElementWriter.ofJson().formatPlain(el);
        }

        private String snapshotExpression() {
            return "JSON.stringify({"
                    + "title: document.title || '',"
                    + "url: location.href,"
                    + "text: (document.body && document.body.innerText) || '',"
                    + "elements: Array.from(document.querySelectorAll('a[href],button,input,textarea,select,[role=button]'))"
                    + ".slice(0,120).map((e,i)=>({tag:e.tagName.toLowerCase(),id:e.id||'',name:e.getAttribute('name')||'',"
                    + "type:e.getAttribute('type')||'',text:(e.innerText||e.value||e.getAttribute('aria-label')||'').trim().slice(0,120),"
                    + "href:e.href||'',selector:e.id?'#'+CSS.escape(e.id):(e.getAttribute('name')?e.tagName.toLowerCase()+'[name=\"'+e.getAttribute('name')+'\"]':'')}))"
                    + "})";
        }

        @Override
        public String snapshot() throws Exception {
            if (currentTitle.isEmpty() && currentText.isEmpty()) refreshSnapshot();
            StringBuilder sb = new StringBuilder();
            sb.append("URL: ").append(currentUrl).append('\n');
            sb.append("Title: ").append(currentTitle).append("\n\n");
            String body = currentText == null ? "" : currentText.replaceAll("[ \\t]+\\n", "\n").replaceAll("\\n{3,}", "\n\n").trim();
            if (body.length() > MAX_TEXT) body = body.substring(0, MAX_TEXT) + "\n... [page text truncated]";
            sb.append(body).append("\n\nInteractive elements:\n");
            NArrayElement arr = NElementReader.ofJson().read(elementsJson).asArray().orNull();
            int n = 0;
            if (arr != null) {
                for (NElement item : arr.children()) {
                    if (n >= MAX_ELEMENTS) {
                        sb.append("- ... more elements omitted\n");
                        break;
                    }
                    NObjectElement e = item.asObject().orNull();
                    if (e == null) continue;
                    String tag = e.getStringValue("tag").orElse("element");
                    String id = e.getStringValue("id").orElse("");
                    String name = e.getStringValue("name").orElse("");
                    String type = e.getStringValue("type").orElse("");
                    String text = e.getStringValue("text").orElse("");
                    String href = e.getStringValue("href").orElse("");
                    String selector = !id.isBlank() ? "#" + id
                            : !name.isBlank() ? tag + "[name=\"" + cssEscape(name) + "\"]"
                            : tag;
                    sb.append("- ").append(selector);
                    if (!text.isBlank()) sb.append(": ").append(clip(text, 80));
                    if (!type.isBlank()) sb.append(" [").append(type).append("]");
                    if (!href.isBlank()) sb.append(" -> ").append(href);
                    sb.append('\n');
                    n++;
                }
            }
            if (n == 0) sb.append("- (none)\n");
            return sb.toString().trim();
        }

        private String targetExpression(String selector, String text) {
            StringBuilder js = new StringBuilder("(()=>{");
            if (!NBlankable.isBlank(selector)) {
                js.append("try{return document.querySelector(")
                        .append(jsonString(selector))
                        .append(");}catch(e){return null;}");
            } else {
                String needle = text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
                js.append("const needle=").append(jsonString(needle)).append(";")
                        .append("const els=Array.from(document.querySelectorAll('a,button,input[type=submit],input[type=button],[role=button],label'));")
                        .append("return els.find(e=>((e.innerText||e.value||e.getAttribute('aria-label')||'').toLowerCase().includes(needle))) || null;");
            }
            js.append("})()");
            return js.toString();
        }

        private String clickableUrlExpression() {
            return "(()=>{const e=window.__naruTarget; if(!e) return ''; const a=e.closest ? e.closest('a') : null; "
                    + "if(a && a.href) return a.href; const f=e.closest ? e.closest('form') : null; "
                    + "if(f){const act=f.getAttribute('action')||location.href; try{return new URL(act, location.href).href;}catch(e){return location.href;}} "
                    + "return '';})()";
        }

        private String prepareTarget(String selector, String text) {
            String js = "window.__naruTarget = " + targetExpression(selector, text) + "; "
                    + "(window.__naruTarget ? (window.__naruTarget.scrollIntoView({block:'center'}), true) : false)";
            return evalString(js);
        }

        @Override
        public String click(String selector, String text, java.util.function.Function<String, String> urlCheck) throws Exception {
            String found = prepareTarget(selector, text);
            if (!"true".equals(found)) {
                return "No clickable element matched"
                        + (NBlankable.isBlank(selector) ? "" : " selector '" + selector + "'")
                        + (NBlankable.isBlank(text) ? "" : " text '" + text + "'")
                        + ". Use browser_snapshot to see the available links and controls.";
            }
            String nextUrl = evalString(clickableUrlExpression());
            if (!NBlankable.isBlank(nextUrl) && !nextUrl.equals(currentUrl)) {
                String denied = urlCheck == null ? null : urlCheck.apply(nextUrl);
                if (denied != null) return denied;
            }
            String previousUrl = currentUrl;
            evalString("window.__naruTarget.click(); true");
            waitForLoadIfNavigating(previousUrl);
            refreshSnapshot();
            return snapshot();
        }

        private void waitForLoadIfNavigating(String previousUrl) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
            while (System.nanoTime() < deadline) {
                Thread.sleep(120);
                try {
                    String state = evalString("document.readyState");
                    String location = evalString("location.href");
                    boolean urlChanged = location != null && previousUrl != null && !location.equals(previousUrl);
                    if ("complete".equals(state)) {
                        if (urlChanged) {
                            // give the newly parsed document one paint turn before reading it
                            Thread.sleep(150);
                            return;
                        }
                        // A click that did not navigate (or a form submit still in flight): wait a
                        // little longer before deciding it stayed on the same document.
                        if (System.nanoTime() > deadline - TimeUnit.SECONDS.toNanos(5)) {
                            return;
                        }
                    }
                } catch (RuntimeException ignored) {
                    // execution context swapped while navigating; retry
                }
            }
        }

        @Override
        public String type(String selector, String text, boolean submit, java.util.function.Function<String, String> urlCheck) throws Exception {
            String found = prepareTarget(selector, null);
            if (!"true".equals(found)) {
                return "No input element matched selector '" + selector + "'. Use browser_snapshot to see field selectors.";
            }
            String target = jsonString(text == null ? "" : text);
            String js = "(()=>{const e=window.__naruTarget; if(!e) return 'missing';"
                    + "e.focus();"
                    + "if(e.tagName==='SELECT'){const want=" + target + "; for(const o of e.options){if(o.value===want||o.textContent.trim()===want){e.value=o.value;break;}}}"
                    + "else if(e.isContentEditable){e.textContent=" + target + ";} else {e.value=" + target + ";}"
                    + "e.dispatchEvent(new Event('input',{bubbles:true}));"
                    + "e.dispatchEvent(new Event('change',{bubbles:true}));"
                    + "return 'ok';})()";
            String result = evalString(js);
            if (!"ok".equals(result)) return "No input element matched selector '" + selector + "'.";
            if (submit) {
                String action = evalString("(()=>{const e=window.__naruTarget; const f=e.closest?e.closest('form'):null; "
                        + "if(!f) return ''; const act=f.getAttribute('action')||location.href; try{return new URL(act,location.href).href;}catch(e){return location.href;}})()");
                if (!NBlankable.isBlank(action)) {
                    String denied = urlCheck == null ? null : urlCheck.apply(action);
                    if (denied != null) return denied;
                }
                String previousUrl = currentUrl;
                evalString("(()=>{const e=window.__naruTarget; const f=e.closest?e.closest('form'):null; "
                        + "if(f){if(f.requestSubmit) f.requestSubmit(); else f.submit(); return true;} "
                        + "const b=e.closest?e.closest('button,input[type=submit]'):null; if(b){b.click();return true;} return false;})()");
                waitForLoadIfNavigating(previousUrl);
                refreshSnapshot();
            } else {
                refreshSnapshot();
            }
            return snapshot();
        }

        @Override
        public byte[] screenshot() throws Exception {
            NObjectElement result = send("Page.captureScreenshot", NElement.ofObjectBuilder()
                    .set("format", "png").set("captureBeyondViewport", true).build()).asObject().orNull();
            String base64 = result == null ? null : result.getStringValue("data").orNull();
            if (NBlankable.isBlank(base64)) throw new IllegalStateException("browser returned no screenshot data");
            return java.util.Base64.getDecoder().decode(base64);
        }

        @Override
        public String evaluate(String expression) {
            if (expression == null) return "undefined";
            String value = evalString(expression);
            return value == null ? "undefined" : value;
        }

        @Override
        public void close() {
            try {
                if (socket != null) {
                    try {
                        send("Browser.close", NObjectElement.ofEmpty());
                    } catch (RuntimeException ignored) {
                    }
                    socket.abort();
                }
            } catch (RuntimeException ignored) {
            }
            process.destroy();
            try {
                if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly();
            } catch (InterruptedException e) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
            }
            deleteTree(userDataDir);
        }

        private static void deleteTree(Path dir) {
            if (dir == null) return;
            try (java.util.stream.Stream<Path> s = Files.walk(dir)) {
                s.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (Exception ignored) {
                    }
                });
            } catch (Exception ignored) {
            }
        }

        private static String jsonString(String s) {
            return NElementWriter.ofJson().formatPlain(NElement.ofString(s == null ? "" : s));
        }
    }
}
