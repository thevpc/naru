package net.thevpc.naru.ext.tools.mcp;

import com.sun.net.httpserver.HttpServer;
import net.thevpc.naru.api.server.NaruOAuthCallbacks;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NElementWriter;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.util.NBlankable;

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * OAuth 2.0 authorization-code flow with PKCE for remote MCP servers.
 *
 * <p>The client starts a loopback redirect listener, opens (or prints) the
 * authorization URL, receives {@code code} + {@code state}, and exchanges the code at the
 * token endpoint with the SHA-256 PKCE verifier. Access and refresh tokens are cached under
 * {@code ~/.cache/naru/mcp-oauth} unless {@code oauth.cache=false} or a
 * {@code oauth.tokenCache} path is given; an unexpired cached access token is reused and a
 * refresh token is preferred over asking the user again.
 */
final class McpOAuth {

    private static final SecureRandom RANDOM = new SecureRandom();

    private McpOAuth() {
    }

    record PendingAuthorization(String authorizationUrl, HttpServer server,
                                CompletableFuture<Callback> callback, String redirectUri,
                                String state, String verifier, String tokenUrl, String clientId,
                                String clientSecret, String scope, String resource,
                                String cachePath, boolean cacheEnabled) {
    }

    record Callback(String code, String error) {
    }

    static boolean isAuthorizationCode(NObjectElement oauth) {
        if (oauth == null) return false;
        String grant = oauth.getStringValue("grantType").orElse(oauth.getStringValue("grant_type").orElse(""));
        if ("authorization_code".equalsIgnoreCase(grant.trim())) return true;
        return !NBlankable.isBlank(authUrl(oauth));
    }

    static String authorizationCodeToken(NObjectElement oauth) {
        return authorizationCodeToken(oauth, McpOAuth::openBrowser);
    }

    static String authorizationCodeToken(NObjectElement oauth, Consumer<String> opener) {
        return authorizationCodeToken(oauth, opener, 180);
    }

    static String authorizationCodeToken(NObjectElement oauth, Consumer<String> opener, int timeoutSeconds) {
        String tokenUrl = oauth.getStringValue("tokenUrl").orNull();
        String clientId = oauth.getStringValue("clientId").orNull();
        if (NBlankable.isBlank(tokenUrl) || NBlankable.isBlank(clientId)) {
            throw new IllegalArgumentException("MCP authorization-code OAuth requires tokenUrl and clientId");
        }
        String authUrl = authUrl(oauth);
        if (NBlankable.isBlank(authUrl)) {
            throw new IllegalArgumentException("MCP authorization-code OAuth requires authorizationUrl");
        }
        String clientSecret = firstNonBlank(oauth.getStringValue("clientSecret").orNull(),
                oauth.getStringValue("secret").orNull());
        String scope = oauth.getStringValue("scope").orNull();
        String resource = oauth.getStringValue("resource").orNull();
        String cachePath = cachePath(oauth);
        boolean cacheEnabled = cachePath != null;

        if (cacheEnabled) {
            String cached = cachedToken(cachePath);
            if (cached != null) return cached;
            String refreshed = refreshCachedToken(cachePath, tokenUrl, clientId, clientSecret, scope);
            if (refreshed != null) return refreshed;
        }

        PendingAuthorization pending = begin(oauth, timeoutSeconds);
        try {
            String auth = pending.authorizationUrl();
            if (NBlankable.isBlank(auth)) throw new IllegalStateException("empty authorization URL");
            try {
                opener.accept(auth);
            } catch (RuntimeException ignored) {
                // a failed browser launch must not lose the printed URL
            }
            System.err.println("MCP OAuth: authorize in your browser: " + auth);
            Callback cb;
            try {
                cb = pending.callback().get(Math.max(1, timeoutSeconds), TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException("MCP OAuth authorization was not completed: " + e.getMessage(), e);
            }
            if (cb.error() != null) {
                throw new IllegalStateException("MCP OAuth authorization failed: " + cb.error());
            }
            if (NBlankable.isBlank(cb.code())) {
                throw new IllegalStateException("MCP OAuth callback contained no authorization code");
            }
            NObjectElement token = exchangeCode(tokenUrl, clientId, clientSecret, cb.code(),
                    pending.redirectUri(), pending.verifier(), scope);
            String access = token.getStringValue("access_token").orNull();
            if (NBlankable.isBlank(access)) {
                throw new IllegalStateException("MCP OAuth token response has no access_token");
            }
            if (cacheEnabled) saveTokenCache(cachePath, token);
            return access;
        } finally {
            if (pending.server() != null) {
                pending.server().stop(0);
            } else {
                NaruOAuthCallbacks.cancel(pending.state());
            }
        }
    }

    static PendingAuthorization begin(NObjectElement oauth, int timeoutSeconds) {
        String tokenUrl = oauth.getStringValue("tokenUrl").orNull();
        String clientId = oauth.getStringValue("clientId").orNull();
        if (NBlankable.isBlank(tokenUrl) || NBlankable.isBlank(clientId)) {
            throw new IllegalArgumentException("MCP authorization-code OAuth requires tokenUrl and clientId");
        }
        String authUrl = authUrl(oauth);
        if (NBlankable.isBlank(authUrl)) {
            throw new IllegalArgumentException("MCP authorization-code OAuth requires authorizationUrl");
        }
        String clientSecret = firstNonBlank(oauth.getStringValue("clientSecret").orNull(),
                oauth.getStringValue("secret").orNull());
        String scope = oauth.getStringValue("scope").orNull();
        String resource = oauth.getStringValue("resource").orNull();
        String redirectConfig = firstNonBlank(oauth.getStringValue("redirectUri").orNull(),
                oauth.getStringValue("redirect_uri").orNull());
        URI redirect = redirectConfig == null ? URI.create("http://127.0.0.1:0/callback")
                : URI.create(redirectConfig.trim());
        if (redirect.getScheme() == null || !(redirect.getScheme().equalsIgnoreCase("http")
                || redirect.getScheme().equalsIgnoreCase("https"))
                || redirect.getHost() == null) {
            throw new IllegalArgumentException("MCP OAuth interactive flow requires an http(s) redirectUri");
        }
        String host = redirect.getHost();
        boolean loopback = "127.0.0.1".equals(host) || "localhost".equals(host)
                || "[::1]".equals(host) || "::1".equals(host);
        String path = redirect.getPath() == null || redirect.getPath().isBlank() ? "/oauth/callback" : redirect.getPath();
        HttpServer server = null;
        String redirectUri;
        if (loopback) {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", redirect.getPort()), 0);
            } catch (Exception e) {
                throw new IllegalStateException("cannot bind MCP OAuth callback listener: " + e.getMessage(), e);
            }
            int port = server.getAddress().getPort();
            String redirectHost = "localhost".equalsIgnoreCase(host) ? "localhost" : "127.0.0.1";
            redirectUri = "http://" + redirectHost + ":" + port + path;
        } else {
            if (redirectConfig == null) {
                throw new IllegalArgumentException("MCP OAuth non-loopback flow requires an explicit redirectUri");
            }
            redirectUri = redirectConfig.trim();
            if (redirectUri.contains("#")) redirectUri = redirectUri.substring(0, redirectUri.indexOf('#'));
        }

        String state = randomToken(32);
        String verifier = randomToken(48);
        String challenge = base64Url(sha256(verifier.getBytes(StandardCharsets.US_ASCII)));
        String url = authUrl + (authUrl.contains("?") ? "&" : "?")
                + "response_type=code"
                + "&client_id=" + enc(clientId)
                + "&redirect_uri=" + enc(redirectUri)
                + "&state=" + enc(state)
                + "&code_challenge=" + enc(challenge)
                + "&code_challenge_method=S256";
        if (!NBlankable.isBlank(scope)) url += "&scope=" + enc(scope);
        if (!NBlankable.isBlank(resource)) url += "&resource=" + enc(resource);

        CompletableFuture<Callback> callback = new CompletableFuture<>();
        if (server != null) {
            final HttpServer localServer = server;
            localServer.createContext(path, exchange -> {
                try {
                    Map<String, String> q = query(exchange.getRequestURI().getRawQuery());
                    String stateReceived = q.get("state");
                    String code = q.get("code");
                    String error = q.get("error");
                    String currentState = stateHolder(localServer);
                    boolean stateOk = currentState == null || currentState.equals(stateReceived);
                    byte[] body;
                    if (!stateOk) {
                        body = "<html><body>Invalid OAuth state. You can close this window.</body></html>"
                                .getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
                        exchange.sendResponseHeaders(400, body.length);
                        exchange.getResponseBody().write(body);
                    } else {
                        String message = error != null ? "Authorization failed: " + error
                                : "Authorization complete. You can close this window.";
                        body = ("<html><body>" + escapeHtml(message) + "</body></html>")
                                .getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
                        exchange.sendResponseHeaders(200, body.length);
                        exchange.getResponseBody().write(body);
                        if (error != null) callback.complete(new Callback(null, error));
                        else if (code != null) callback.complete(new Callback(code, null));
                        else callback.complete(new Callback(null, "callback missing code"));
                    }
                } catch (Exception e) {
                    try {
                        exchange.sendResponseHeaders(500, -1);
                    } catch (Exception ignored) {
                    }
                } finally {
                    exchange.close();
                }
            });
            localServer.start();
            STATE_BY_SERVER.put(localServer, state);
        } else {
            NaruOAuthCallbacks.register(state, url).whenComplete((r, t) -> {
                if (t != null) callback.complete(new Callback(null, t.getMessage() == null ? t.toString() : t.getMessage()));
                else if (r != null) callback.complete(new Callback(r.code(), r.error()));
            });
        }
        return new PendingAuthorization(url, server, callback, redirectUri, state, verifier,
                tokenUrl, clientId, clientSecret, scope, resource, cachePath(oauth), cachePath(oauth) != null);
    }

    private static final Map<HttpServer, String> STATE_BY_SERVER =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private static String stateHolder(HttpServer server) {
        return STATE_BY_SERVER.get(server);
    }

    private static NObjectElement exchangeCode(String tokenUrl, String clientId, String clientSecret,
                                               String code, String redirectUri, String verifier,
                                               String scope) {
        StringBuilder form = new StringBuilder();
        form.append("grant_type=authorization_code");
        form.append("&code=").append(enc(code));
        form.append("&redirect_uri=").append(enc(redirectUri));
        form.append("&client_id=").append(enc(clientId));
        form.append("&code_verifier=").append(enc(verifier));
        if (!NBlankable.isBlank(clientSecret)) form.append("&client_secret=").append(enc(clientSecret));
        if (!NBlankable.isBlank(scope)) form.append("&scope=").append(enc(scope));
        return postToken(tokenUrl, form.toString());
    }

    private static NObjectElement postToken(String tokenUrl, String form) {
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .build();
            HttpRequest request = HttpRequest.newBuilder(URI.create(tokenUrl.trim()))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(form))
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                String body = response.body() == null ? "" : response.body();
                if (body.length() > 600) body = body.substring(0, 600) + "…";
                throw new IllegalStateException("MCP OAuth token request failed with HTTP "
                        + response.statusCode() + (body.isBlank() ? "" : ": " + body));
            }
            NElement root = NElementReader.ofJson().read(response.body());
            NObjectElement obj = root.asObject().orNull();
            if (obj == null) throw new IllegalStateException("MCP OAuth token response was not a JSON object");
            return obj;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("MCP OAuth token request failed: " + e.getMessage(), e);
        }
    }

    // ── token cache / refresh ───────────────────────────────────────────────

    private static String cachePath(NObjectElement oauth) {
        String disabled = oauth.getStringValue("cache").orNull();
        if ("false".equalsIgnoreCase(disabled)) return null;
        String configured = oauth.getStringValue("tokenCache").orNull();
        if (!NBlankable.isBlank(configured)) {
            if ("none".equalsIgnoreCase(configured.trim()) || "false".equalsIgnoreCase(configured.trim())) {
                return null;
            }
            return configured.trim();
        }
        String home = System.getProperty("user.home", ".");
        String key = sha256Hex((oauth.getStringValue("tokenUrl").orElse("") + "\n"
                + oauth.getStringValue("clientId").orElse("") + "\n"
                + oauth.getStringValue("scope").orElse("")).getBytes(StandardCharsets.UTF_8));
        return Path.of(home, ".cache", "naru", "mcp-oauth", key + ".json").toString();
    }

    private static String cachedToken(String cachePath) {
        try {
            Path p = Path.of(cachePath);
            if (!Files.isRegularFile(p)) return null;
            NElement root = NElementReader.ofJson().read(Files.readString(p, StandardCharsets.UTF_8));
            NObjectElement o = root.asObject().orNull();
            if (o == null) return null;
            String access = o.getStringValue("access_token").orNull();
            if (NBlankable.isBlank(access)) return null;
            long expiresAt = o.getLongValue("expires_at").orElse(Long.MAX_VALUE);
            if (expiresAt <= Instant.now().getEpochSecond() + 30) return null;
            return access;
        } catch (Exception e) {
            return null;
        }
    }

    private static String refreshCachedToken(String cachePath, String tokenUrl, String clientId,
                                             String clientSecret, String scope) {
        try {
            Path p = Path.of(cachePath);
            if (!Files.isRegularFile(p)) return null;
            NElement root = NElementReader.ofJson().read(Files.readString(p, StandardCharsets.UTF_8));
            NObjectElement o = root.asObject().orNull();
            if (o == null) return null;
            String refresh = o.getStringValue("refresh_token").orNull();
            if (NBlankable.isBlank(refresh)) return null;
            StringBuilder form = new StringBuilder()
                    .append("grant_type=refresh_token")
                    .append("&refresh_token=").append(enc(refresh))
                    .append("&client_id=").append(enc(clientId));
            if (!NBlankable.isBlank(clientSecret)) form.append("&client_secret=").append(enc(clientSecret));
            if (!NBlankable.isBlank(scope)) form.append("&scope=").append(enc(scope));
            NObjectElement token = postToken(tokenUrl, form.toString());
            String access = token.getStringValue("access_token").orNull();
            if (NBlankable.isBlank(access)) return null;
            // preserve an existing refresh token when the refresh response does not rotate it
            if (token.getStringValue("refresh_token").orNull() == null) {
                token = mergeRefreshToken(token, refresh);
            }
            saveTokenCache(cachePath, token);
            return access;
        } catch (Exception e) {
            return null;
        }
    }

    private static NObjectElement mergeRefreshToken(NObjectElement token, String refresh) {
        var b = NElement.ofObjectBuilder();
        for (var pair : token.namedPairs()) {
            b.set(pair.key().asStringValue().orElse(""), pair.value());
        }
        b.set("refresh_token", refresh);
        return b.build();
    }

    private static void saveTokenCache(String cachePath, NObjectElement token) {
        try {
            Path p = Path.of(cachePath);
            if (p.getParent() != null) Files.createDirectories(p.getParent());
            var b = NElement.ofObjectBuilder();
            String access = token.getStringValue("access_token").orNull();
            if (access != null) b.set("access_token", access);
            String refresh = token.getStringValue("refresh_token").orNull();
            if (refresh != null) b.set("refresh_token", refresh);
            String type = token.getStringValue("token_type").orNull();
            if (type != null) b.set("token_type", type);
            long expiresIn = token.getLongValue("expires_in").orElse(3600L);
            b.set("expires_at", Instant.now().getEpochSecond() + Math.max(0, expiresIn));
            String json = NElementWriter.ofJson().formatPlain(b.build());
            Path tmp = p.resolveSibling(p.getFileName() + ".tmp");
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, p, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception ex) {
                Files.move(tmp, p, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception ignored) {
        }
    }

    private static String authUrl(NObjectElement oauth) {
        return firstNonBlank(oauth.getStringValue("authorizationUrl").orNull(),
                oauth.getStringValue("authorizeUrl").orNull(),
                oauth.getStringValue("authUrl").orNull(),
                oauth.getStringValue("authorizationEndpoint").orNull());
    }

    private static void openBrowser(String url) {
        try {
            if (!GraphicsEnvironment.isHeadless() && Desktop.isDesktopSupported()
                    && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
                return;
            }
        } catch (Exception ignored) {
        }
        try {
            String os = System.getProperty("os.name", "").toLowerCase();
            List<String> cmd;
            if (os.contains("mac")) cmd = List.of("open", url);
            else if (os.contains("win")) cmd = List.of("rundll32", "url.dll,FileProtocolHandler", url);
            else cmd = List.of("xdg-open", url);
            new ProcessBuilder(cmd).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        } catch (Exception ignored) {
        }
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) return out;
        for (String part : raw.split("&")) {
            int eq = part.indexOf('=');
            String k = eq < 0 ? part : part.substring(0, eq);
            String v = eq < 0 ? "" : part.substring(eq + 1);
            out.put(URLDecoder.decode(k, StandardCharsets.UTF_8),
                    URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
        return out;
    }

    private static String enc(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static String randomToken(int bytes) {
        byte[] buf = new byte[bytes];
        RANDOM.nextBytes(buf);
        return base64Url(buf);
    }

    private static String base64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sha256Hex(byte[] bytes) {
        byte[] d = sha256(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (!NBlankable.isBlank(v)) return v.trim();
        }
        return null;
    }

    private static String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
