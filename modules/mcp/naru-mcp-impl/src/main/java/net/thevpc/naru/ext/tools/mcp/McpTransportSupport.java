package net.thevpc.naru.ext.tools.mcp;

import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.elem.NPairElement;
import net.thevpc.nuts.util.NBlankable;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Resolves authentication headers for an MCP transport.
 *
 * <p>Supports static headers, a static bearer token, the OAuth client-credentials grant
 * ({@code oauth.tokenUrl}, {@code clientId}, {@code clientSecret}, optional {@code scope} and
 * {@code audience}), and interactive OAuth authorization-code + PKCE when
 * {@code authorizationUrl} is configured (see {@link McpOAuth}). OAuth tokens are obtained
 * when the toolset opens and carried as {@code Authorization: Bearer …}; the remote
 * endpoint is the only party that sees them.
 */
final class McpTransportSupport {

    private McpTransportSupport() {
    }

    static Map<String, String> headers(NObjectElement config) {
        return headers(config, null);
    }

    static Map<String, String> headers(NObjectElement config,
                                       java.util.function.Consumer<String> authorizationOpener) {
        Map<String, String> out = new LinkedHashMap<>();
        if (config == null) {
            return out;
        }
        NObjectElement headers = config.getObject("headers").orElse(null);
        if (headers != null) {
            for (NPairElement pair : headers.namedPairs()) {
                String key = pair.key().asStringValue().orNull();
                String value = pair.value().asStringValue().orNull();
                if (!NBlankable.isBlank(key) && value != null) {
                    out.put(key, value);
                }
            }
        }
        if (!hasHeader(out, "Authorization")) {
            String bearer = config.getStringValue("bearer")
                    .orElse(config.getStringValue("token").orNull());
            if (!NBlankable.isBlank(bearer)) {
                out.put("Authorization", "Bearer " + bearer.trim());
            }
        }
        NObjectElement oauth = config.getObject("oauth").orNull();
        if (oauth == null) {
            NObjectElement auth = config.getObject("auth").orNull();
            if (auth != null && auth.getStringValue("tokenUrl").isPresent()) {
                oauth = auth;
            }
        }
        if (oauth != null && !hasHeader(out, "Authorization")) {
            String token = McpOAuth.isAuthorizationCode(oauth)
                    ? (authorizationOpener == null
                        ? McpOAuth.authorizationCodeToken(oauth)
                        : McpOAuth.authorizationCodeToken(oauth, authorizationOpener))
                    : fetchClientCredentialsToken(oauth);
            if (!NBlankable.isBlank(token)) {
                out.put("Authorization", "Bearer " + token);
            }
        }
        return out;
    }

    private static boolean hasHeader(Map<String, String> headers, String name) {
        for (String key : headers.keySet()) {
            if (key.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    static String fetchClientCredentialsToken(NObjectElement oauth) {
        String tokenUrl = oauth.getStringValue("tokenUrl").orNull();
        String clientId = oauth.getStringValue("clientId").orNull();
        String clientSecret = oauth.getStringValue("clientSecret").orNull();
        if (NBlankable.isBlank(tokenUrl) || NBlankable.isBlank(clientId)) {
            throw new IllegalArgumentException("MCP oauth requires tokenUrl and clientId");
        }
        if (NBlankable.isBlank(clientSecret)) {
            clientSecret = oauth.getStringValue("secret").orNull();
        }
        StringBuilder form = new StringBuilder();
        form.append("grant_type=client_credentials");
        form.append("&client_id=").append(enc(clientId));
        if (!NBlankable.isBlank(clientSecret)) {
            form.append("&client_secret=").append(enc(clientSecret));
        }
        String scope = oauth.getStringValue("scope").orNull();
        if (!NBlankable.isBlank(scope)) {
            form.append("&scope=").append(enc(scope));
        }
        String audience = oauth.getStringValue("audience").orNull();
        if (!NBlankable.isBlank(audience)) {
            form.append("&audience=").append(enc(audience));
        }
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .build();
            HttpRequest request = HttpRequest.newBuilder(URI.create(tokenUrl.trim()))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(form.toString()))
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                throw new IllegalStateException("MCP oauth token request failed with HTTP "
                        + response.statusCode());
            }
            NElement root = NElementReader.ofJson().read(response.body());
            String token = root.asObject().flatMap(o -> o.getStringValue("access_token")).orNull();
            if (NBlankable.isBlank(token)) {
                throw new IllegalStateException("MCP oauth token response has no access_token");
            }
            return token;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("MCP oauth token request failed: " + e.getMessage(), e);
        }
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
