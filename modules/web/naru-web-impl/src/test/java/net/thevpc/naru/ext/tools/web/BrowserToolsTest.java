package net.thevpc.naru.ext.tools.web;

import com.sun.net.httpserver.HttpServer;
import net.thevpc.naru.api.access.NaruAccessEffect;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruPermissionRule;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.registry.NaruToolCallContext;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.util.NOptional;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BrowserToolsTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    private static class Context implements NaruToolCallContext {
        private final NaruTask task;
        private final Map<String, NElement> args;

        Context(NaruTask task, Map<String, Object> args) {
            this.task = task;
            java.util.Map<String, NElement> b = new java.util.LinkedHashMap<>();
            args.forEach((k, v) -> b.put(k, NElement.of(v)));
            this.args = b;
        }

        @Override public Map<String, NElement> arguments() { return args; }
        @Override public NaruTask task() { return task; }
        @Override public NOptional<NElement> arg(String name) { return args.containsKey(name) ? NOptional.of(args.get(name)) : NOptional.ofEmpty(); }
        @Override public NOptional<String> stringArg(String name) {
            return arg(name).map(x -> x.asStringValue().orNull());
        }
        @Override public NOptional<Number> numberArg(String name) {
            return arg(name).map(x -> x.asNumberValue().orNull());
        }
        @Override public NOptional<Integer> intArg(String name) {
            return numberArg(name).map(Number::intValue);
        }
        @Override public NOptional<Long> longArg(String name) {
            return numberArg(name).map(Number::longValue);
        }
        @Override public NOptional<Boolean> booleanArg(String name) {
            return arg(name).map(x -> x.asBooleanValue().orNull());
        }
    }

    private static NaruTask task() {
        NPath dir = NPath.ofTempFolder("naru-browser-" + System.nanoTime());
        NaruWorkspace ws = NaruWorkspace.of();
        ws.projectDirectory(dir);
        NaruSession s = ws.newSession()
                .sessionDir(dir)
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(false)
                .build();
        NaruTask t = s.newTask(NaruTaskSpec.of());
        t.setTaskEnv("naru.browser.backend", NElement.of("dom"));
        return t;
    }

    @Test
    void navigateClickAndFormSubmissionWorkInLightweightBrowser() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            String path = exchange.getRequestURI().getPath();
            String html;
            int status = 200;
            if ("/submit".equals(path)) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                String q = "";
                for (String part : body.split("&")) {
                    if (part.startsWith("q=")) q = URLDecoder.decode(part.substring(2), StandardCharsets.UTF_8);
                }
                html = "<html><head><title>Submitted</title></head><body><h1>Echo " + q + "</h1></body></html>";
            } else if ("/second".equals(path)) {
                html = "<html><head><title>Second</title></head><body>Second Page</body></html>";
            } else {
                html = "<html><head><title>Home</title></head><body>"
                        + "<h1>Home Page</h1><a href=\"/second\">Second</a>"
                        + "<form method=\"post\" action=\"/submit\">"
                        + "<input name=\"q\"><button type=\"submit\">Go</button></form></body></html>";
            }
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            NaruTask t = task();
            String home = new BrowserTools.NavigateTool().execute(new Context(t, Map.of("url", base + "/")));
            assertTrue(home.contains("Home Page"), home);
            assertTrue(home.contains("Second"), home);
            assertTrue(home.contains("input[name=\"q\"]"), home);

            String second = new BrowserTools.ClickTool().execute(new Context(t, Map.of("text", "Second")));
            assertTrue(second.contains(base + "/second"), second);
            assertTrue(second.contains("Second Page"), second);

            new BrowserTools.NavigateTool().execute(new Context(t, Map.of("url", base + "/")));
            String submitted = new BrowserTools.TypeTool().execute(new Context(t, Map.of(
                    "selector", "input[name=\"q\"]", "text", "hello world", "submit", true)));
            assertTrue(submitted.contains("Echo hello world"), submitted);
            assertTrue(requests.get() >= 4, "requests: " + requests.get());
            String shot = new BrowserTools.ScreenshotTool().execute(new Context(t, Map.of("path", "dom.png")));
            assertTrue(shot.contains("Saved screenshot"), shot);
            byte[] png = Files.readAllBytes(t.resolve("dom.png").toFile().get().toPath());
            assertTrue(png.length > 100, "DOM fallback screenshot is a real PNG");
            assertEquals((byte) 0x89, png[0]);
            assertEquals((byte) 'P', png[1]);
            assertEquals("Browser closed.", new BrowserTools.CloseTool().execute(new Context(t, Map.of())));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void navigationIsBlockedByAccessPolicyBeforeAnyRequest() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            byte[] bytes = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            NaruTask t = task();
            t.session().accessPolicy().putRule(new NaruPermissionRule()
                    .id("deny-local-browser")
                    .resourceType(NaruResourceType.URL)
                    .patterns("**127.0.0.1**")
                    .actions(NaruAction.FETCH)
                    .effect(NaruAccessEffect.DENY));
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            String result = new BrowserTools.NavigateTool().execute(new Context(t, Map.of("url", url)));
            assertTrue(result.startsWith("ERROR: permission denied"), result);
            assertEquals(0, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void chromiumBackendNavigatesClicksTypesAndScreenshotsWhenAvailable() throws Exception {
        Assumptions.assumeTrue(findBrowser() != null, "no Chromium/Chrome executable on PATH");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String html;
            if ("/second".equals(path)) {
                html = "<html><head><title>Second</title></head><body><h1 id='head'>Second Page</h1></body></html>";
            } else if ("/echo".equals(path)) {
                String query = exchange.getRequestURI().getQuery();
                html = "<html><head><title>Echo</title></head><body><h1 id='head'>Echo " + query + "</h1></body></html>";
            } else {
                html = "<html><head><title>Home</title></head><body>"
                        + "<input id='name' name='name'><button id='go' onclick=\"location.href='/echo?'+document.getElementById('name').value\">Go</button>"
                        + "<a href='/second'>Second</a></body></html>";
            }
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            NaruTask t = task();
            t.setTaskEnv("naru.browser.backend", NElement.of("cdp"));
            String home = new BrowserTools.NavigateTool().execute(new Context(t, Map.of("url", base + "/")));
            assertTrue(home.contains("Home"), home);
            String evaluated = new BrowserTools.EvalTool().execute(new Context(t, Map.of("expression", "document.title")));
            assertTrue(evaluated.contains("Home"), evaluated);
            String second = new BrowserTools.ClickTool().execute(new Context(t, Map.of("text", "Second")));
            assertTrue(second.contains("Second Page"), second);
            new BrowserTools.NavigateTool().execute(new Context(t, Map.of("url", base + "/")));
            new BrowserTools.TypeTool().execute(new Context(t, Map.of(
                    "selector", "#name", "text", "Ada")));
            String echoed = new BrowserTools.ClickTool().execute(new Context(t, Map.of("selector", "#go")));
            assertTrue(echoed.contains("Echo Ada"), echoed);
            String shot = new BrowserTools.ScreenshotTool().execute(new Context(t, Map.of("path", "shot.png")));
            assertTrue(shot.contains("Saved screenshot"), shot);
            Path png = t.resolve("shot.png").toFile().get().toPath();
            assertTrue(Files.size(png) > 100, "screenshot is a real PNG");
            byte[] magic = Files.readAllBytes(png);
            assertEquals((byte) 0x89, magic[0]);
            assertEquals((byte) 'P', magic[1]);
            assertEquals("Browser closed.", new BrowserTools.CloseTool().execute(new Context(t, Map.of())));
        } finally {
            server.stop(0);
        }
    }

    private static Path findBrowser() {
        String path = System.getenv("PATH");
        if (path == null) return null;
        for (String dir : path.split(java.io.File.pathSeparator)) {
            for (String name : new String[]{"chromium", "chromium-browser", "google-chrome", "chrome"}) {
                Path p = Path.of(dir, name);
                if (Files.isExecutable(p)) return p;
            }
        }
        return null;
    }
}
