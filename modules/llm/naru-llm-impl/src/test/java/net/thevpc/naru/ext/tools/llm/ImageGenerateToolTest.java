package net.thevpc.naru.ext.tools.llm;

import com.sun.net.httpserver.HttpServer;
import net.thevpc.naru.api.access.NaruAccessEffect;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruPermissionRule;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ImageGenerateToolTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    private static NaruTask task() {
        NPath dir = NPath.ofTempFolder("naru-image-gen-" + System.nanoTime());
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
    void generatesAndSavesImageFromBase64Response() throws Exception {
        byte[] png = new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 1, 2, 3};
        String b64 = Base64.getEncoder().encodeToString(png);
        AtomicReference<String> auth = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/images/generations", exchange -> {
            calls.incrementAndGet();
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = ("{\"data\":[{\"b64_json\":\"" + b64 + "\"}]}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            NaruTask t = task();
            t.setTaskEnv(ImageGenerateTool.BASE_URL_KEY,
                    NElement.of("http://127.0.0.1:" + server.getAddress().getPort() + "/v1"));
            t.setTaskEnv(ImageGenerateTool.API_KEY_KEY, NElement.of("image-key"));
            t.setTaskEnv(ImageGenerateTool.MODEL_KEY, NElement.of("test-image-model"));
            String result = new ImageGenerateTool().execute(new Context(t, Map.of(
                    "prompt", "a red square", "path", "art/red.png", "size", "512x512")));
            assertTrue(result.contains("Generated image"), result);
            assertTrue(result.contains("test-image-model"), result);
            assertEquals("Bearer image-key", auth.get());
            assertTrue(body.get().contains("\"prompt\": \"a red square\""), body.get());
            assertTrue(body.get().contains("\"size\": \"512x512\""), body.get());
            assertTrue(body.get().contains("\"model\": \"test-image-model\""), body.get());
            java.nio.file.Path out = t.resolve("art/red.png").toFile().get().toPath();
            assertTrue(Files.isRegularFile(out), "image file was written: " + out);
            assertArrayEquals(png, Files.readAllBytes(out));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void deniedImageEndpointNeverReachesNetwork() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/images/generations", exchange -> {
            calls.incrementAndGet();
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.start();
        try {
            NaruTask t = task();
            t.session().accessPolicy().putRule(new NaruPermissionRule()
                    .id("deny-image-host")
                    .resourceType(NaruResourceType.URL)
                    .patterns("**127.0.0.1**")
                    .actions(NaruAction.FETCH)
                    .effect(NaruAccessEffect.DENY));
            t.setTaskEnv(ImageGenerateTool.BASE_URL_KEY,
                    NElement.of("http://127.0.0.1:" + server.getAddress().getPort() + "/v1"));
            t.setTaskEnv(ImageGenerateTool.API_KEY_KEY, NElement.of("image-key"));
            String result = ImageGenerateTool.generate(t, "prompt", "x.png", null, null, null);
            assertTrue(result.startsWith("ERROR: permission denied"), result);
            assertFalse(calls.get() > 0, "no request should reach the denied host");
        } finally {
            server.stop(0);
        }
    }

    private static final class Context implements net.thevpc.naru.api.registry.NaruToolCallContext {
        private final NaruTask task;
        private final Map<String, NElement> args;

        Context(NaruTask task, Map<String, Object> args) {
            this.task = task;
            var b = new java.util.LinkedHashMap<String, NElement>();
            args.forEach((k, v) -> b.put(k, NElement.of(v)));
            this.args = b;
        }

        @Override public Map<String, NElement> arguments() { return args; }
        @Override public NaruTask task() { return task; }
        @Override public net.thevpc.nuts.util.NOptional<NElement> arg(String name) {
            return args.containsKey(name) ? net.thevpc.nuts.util.NOptional.of(args.get(name)) : net.thevpc.nuts.util.NOptional.ofEmpty();
        }
        @Override public net.thevpc.nuts.util.NOptional<String> stringArg(String name) {
            return arg(name).map(x -> x.asStringValue().orNull());
        }
        @Override public net.thevpc.nuts.util.NOptional<Number> numberArg(String name) {
            return arg(name).map(x -> x.asNumberValue().orNull());
        }
        @Override public net.thevpc.nuts.util.NOptional<Integer> intArg(String name) {
            return numberArg(name).map(Number::intValue);
        }
        @Override public net.thevpc.nuts.util.NOptional<Long> longArg(String name) {
            return numberArg(name).map(Number::longValue);
        }
        @Override public net.thevpc.nuts.util.NOptional<Boolean> booleanArg(String name) {
            return arg(name).map(x -> x.asBooleanValue().orNull());
        }
    }
}
