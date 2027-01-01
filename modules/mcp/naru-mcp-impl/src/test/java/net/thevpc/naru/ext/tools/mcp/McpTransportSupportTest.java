package net.thevpc.naru.ext.tools.mcp;

import com.sun.net.httpserver.HttpServer;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NObjectElement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.thevpc.naru.api.server.NaruOAuthCallbacks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    @Test
    void interactiveAuthorizationCodePkceRedirectsAndExchangesWithVerifier() throws Exception {
        AtomicReference<String> tokenForm = new AtomicReference<>();
        AtomicReference<String> authorizeQuery = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/authorize", exchange -> {
            authorizeQuery.set(exchange.getRequestURI().getRawQuery());
            byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/token", exchange -> {
            tokenForm.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = "{\"access_token\":\"code-token\",\"token_type\":\"Bearer\",\"expires_in\":3600}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            Path cache = Files.createTempFile("naru-mcp-oauth-", ".json");
            Files.deleteIfExists(cache);
            String json = """
                    {"oauth":{
                      "authorizationUrl":"http://127.0.0.1:%d/authorize",
                      "tokenUrl":"http://127.0.0.1:%d/token",
                      "clientId":"pub-client",
                      "scope":"mcp.tools",
                      "redirectUri":"http://127.0.0.1:0/callback",
                      "tokenCache":"%s"
                    }}
                    """.formatted(port, port, cache.toString().replace("\\", "/"));
            AtomicInteger opened = new AtomicInteger();
            Map<String, String> headers = McpTransportSupport.headers(config(json), authUrl -> {
                opened.incrementAndGet();
                try {
                    URI u = URI.create(authUrl);
                    authorizeQuery.set(u.getRawQuery());
                    Map<String, String> q = parseQuery(u.getRawQuery());
                    String redirect = q.get("redirect_uri");
                    String state = q.get("state");
                    new Thread(() -> {
                        try {
                            HttpRequest req = HttpRequest.newBuilder(URI.create(
                                            redirect + "?code=auth-code-123&state="
                                                    + java.net.URLEncoder.encode(state, StandardCharsets.UTF_8)))
                                    .GET().build();
                            HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.discarding());
                        } catch (Exception ignored) {
                        }
                    }).start();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            assertEquals("Bearer code-token", headers.get("Authorization"));
            assertEquals(1, opened.get());
            Map<String, String> q = parseQuery(authorizeQuery.get());
            assertEquals("code", q.get("response_type"));
            assertEquals("pub-client", q.get("client_id"));
            assertEquals("S256", q.get("code_challenge_method"));
            assertEquals("mcp.tools", q.get("scope"));
            String sent = tokenForm.get();
            assertFalse(sent == null || sent.isBlank(), "token request body");
            assertFalse(!sent.contains("grant_type=authorization_code"), sent);
            assertFalse(!sent.contains("code=auth-code-123"), sent);
            assertFalse(!sent.contains("client_id=pub-client"), sent);
            Map<String, String> form = parseQuery(sent);
            String verifier = form.get("code_verifier");
            assertFalse(verifier == null || verifier.isBlank(), "PKCE verifier must be sent");
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII));
            String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
            assertEquals(challenge, q.get("code_challenge"));

            // A second transport open reuses the cached access token and does not reopen auth.
            Map<String, String> cached = McpTransportSupport.headers(config(json), authUrl -> {
                throw new AssertionError("cached token should avoid interactive authorization");
            });
            assertEquals("Bearer code-token", cached.get("Authorization"));
        } finally {
            server.stop(0);
        }
    }

    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null) return out;
        for (String part : raw.split("&")) {
            int eq = part.indexOf('=');
            String k = eq < 0 ? part : part.substring(0, eq);
            String v = eq < 0 ? "" : part.substring(eq + 1);
            out.put(URLDecoder.decode(k, StandardCharsets.UTF_8),
                    URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
        return out;
    }

    @Test
    void externalRedirectCallbackCompletesThroughHostRegistry() throws Exception {
        AtomicReference<String> tokenForm = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", exchange -> {
            tokenForm.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = "{\"access_token\":\"remote-token\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            String json = """
                    {"oauth":{
                      "authorizationUrl":"http://127.0.0.1:%d/authorize",
                      "tokenUrl":"http://127.0.0.1:%d/token",
                      "clientId":"web-client",
                      "redirectUri":"http://naru.example.test/oauth/callback",
                      "cache":false
                    }}
                    """.formatted(port, port);
            Map<String, String> headers = McpTransportSupport.headers(config(json), authUrl -> {
                try {
                    Map<String, String> q = parseQuery(URI.create(authUrl).getRawQuery());
                    assertEquals("http://naru.example.test/oauth/callback", q.get("redirect_uri"));
                    new Thread(() -> {
                        try {
                            Thread.sleep(100);
                            NaruOAuthCallbacks.complete(q.get("state"), "remote-code", null);
                        } catch (Exception ignored) {
                        }
                    }).start();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            assertEquals("Bearer remote-token", headers.get("Authorization"));
            assertTrue(tokenForm.get().contains("code=remote-code"), tokenForm.get());
            assertTrue(tokenForm.get().contains("redirect_uri=http"), tokenForm.get());
        } finally {
            server.stop(0);
        }
    }
}
