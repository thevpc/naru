package net.thevpc.naru.ext.tools.mcp;

import com.sun.net.httpserver.HttpServer;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NObjectElement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class McpTransportSupportTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    private static NObjectElement config(String json) {
        return NElementReader.ofJson().read(json).asObject().get();
    }

    @Test
    void staticHeadersAndBearerAreMergedWithExplicitAuthorizationWinning() {
        Map<String, String> headers = McpTransportSupport.headers(config("""
                {"headers":{"X-Trace":"one"},"bearer":"token-1"}
                """));
        assertEquals("one", headers.get("X-Trace"));
        assertEquals("Bearer token-1", headers.get("Authorization"));

        Map<String, String> explicit = McpTransportSupport.headers(config("""
                {"headers":{"authorization":"Bearer custom"},"bearer":"ignored"}
                """));
        assertEquals("Bearer custom", explicit.get("authorization"));
        assertFalse(explicit.containsKey("Authorization"));
    }

    @Test
    void oauthClientCredentialsTokenIsFetchedAndUsedAsBearer() throws Exception {
        AtomicReference<String> form = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", exchange -> {
            form.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = "{\"access_token\":\"tok-from-server\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            Map<String, String> headers = McpTransportSupport.headers(config("""
                    {"oauth":{"tokenUrl":"http://127.0.0.1:%d/token",
                              "clientId":"client one",
                              "clientSecret":"s3cr3t",
                              "scope":"mcp.read"}}
                    """.formatted(port)));
            assertEquals("Bearer tok-from-server", headers.get("Authorization"));
            String sent = form.get();
            assertFalse(sent == null || sent.isBlank(), "token request must carry a form body");
            assertFalse(!sent.contains("grant_type=client_credentials"), sent);
            assertFalse(!sent.contains("client_id=client+one"), sent);
            assertFalse(!sent.contains("client_secret=s3cr3t"), sent);
            assertFalse(!sent.contains("scope=mcp.read"), sent);
        } finally {
            server.stop(0);
        }
    }
}
