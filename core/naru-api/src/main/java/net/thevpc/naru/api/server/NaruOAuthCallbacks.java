package net.thevpc.naru.api.server;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Host bridge for browser-based OAuth redirects (for example MCP authorization-code
 * flows) when the server runs remotely and cannot rely on a loopback listener.
 *
 * <p>A client registers a random {@code state}; the host exposes the authorization URL
 * (the built-in HTTP server offers {@code GET /oauth/callback} and
 * {@code GET /oauth/pending}) and calls {@link #complete(String, String, String)} or the
 * callback route completes it automatically. The waiting token exchange receives the
 * authorization code/error through the returned future.
 */
public final class NaruOAuthCallbacks {

    /** Public state information a host/UI can show while an authorization is pending. */
    public record Pending(String state, String authorizationUrl, Instant createdAt) {
    }

    /** Result of one authorization callback. Exactly one of code/error is set. */
    public record Result(String code, String error) {
    }

    private static final Map<String, Entry> PENDING = new ConcurrentHashMap<>();

    private NaruOAuthCallbacks() {
    }

    private record Entry(String authorizationUrl, ImmediateFuture future, Instant createdAt) {
    }

    /** A CompletableFuture with a public class identity suitable for returning from this API. */
    private static final class ImmediateFuture extends CompletableFuture<Result> {
    }

    public static CompletableFuture<Result> register(String state, String authorizationUrl) {
        if (state == null || state.isBlank()) throw new IllegalArgumentException("state is required");
        ImmediateFuture future = new ImmediateFuture();
        PENDING.put(state, new Entry(authorizationUrl, future, Instant.now()));
        return future;
    }

    /** Lists pending authorizations so a web UI or operator can open the URL. */
    public static List<Pending> pending() {
        List<Pending> out = new ArrayList<>();
        for (Map.Entry<String, Entry> e : PENDING.entrySet()) {
            out.add(new Pending(e.getKey(), e.getValue().authorizationUrl(), e.getValue().createdAt()));
        }
        return out;
    }

    /** Completes a pending state; returns false when it is unknown, already answered, or expired. */
    public static boolean complete(String state, String code, String error) {
        if (state == null) return false;
        Entry e = PENDING.remove(state);
        if (e == null) return false;
        e.future().complete(new Result(code, error));
        return true;
    }

    public static void cancel(String state) {
        if (state == null) return;
        Entry e = PENDING.remove(state);
        if (e != null) e.future().cancel(false);
    }
}
