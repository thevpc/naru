package net.thevpc.naru.api.model;

import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.elem.NElement;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Ordered model candidates for one call. The primary model is always first;
 * fallbacks come from the {@code model.fallbacks} configuration value, a
 * comma/newline-separated list (or array) of {@code provider/model} keys.
 */
public final class NaruModelRouter {
    public static final String FALLBACKS_KEY = "model.fallbacks";

    private NaruModelRouter() {
    }

    public static List<NaruModelConfig> candidates(NaruTask task, NaruModelConfig primary) {
        List<NaruModelConfig> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        if (primary != null) {
            out.add(primary);
            seen.add(primary.key().toString().toLowerCase(Locale.ROOT));
        }
        NElement raw = NaruTaskConfig.resolve(task, FALLBACKS_KEY)
                .map(NaruTaskConfig.Resolved::value).orNull();
        for (String token : fallbackTokens(raw)) {
            NaruModelKey key = parseKey(token);
            if (key == null) continue;
            String k = key.toString().toLowerCase(Locale.ROOT);
            if (!seen.add(k)) continue;
            NaruModelConfig cfg = primary == null
                    ? new NaruModelConfig(key.provider(), key.model())
                    : primary.withProvider(key.provider()).withModel(key.model());
            out.add(cfg);
        }
        return out;
    }

    public static List<String> fallbackKeys(NaruTask task) {
        List<String> out = new ArrayList<>();
        NElement raw = NaruTaskConfig.resolve(task, FALLBACKS_KEY)
                .map(NaruTaskConfig.Resolved::value).orNull();
        for (String token : fallbackTokens(raw)) {
            NaruModelKey key = parseKey(token);
            if (key != null) out.add(key.toString());
        }
        return out;
    }

    private static List<String> fallbackTokens(NElement raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isNull()) return out;
        if (raw.isAnyArray()) {
            for (NElement e : raw.asArray().get()) {
                String s = e.asStringValue().orNull();
                if (s != null && !s.isBlank()) out.add(s.trim());
            }
        } else {
            String s = raw.asStringValue().orNull();
            if (s != null && !s.isBlank()) {
                for (String p : s.split("[,\\n]+")) {
                    if (!p.isBlank()) out.add(p.trim());
                }
            }
        }
        return out;
    }

    private static NaruModelKey parseKey(String token) {
        if (token == null || token.isBlank()) return null;
        String t = token.trim();
        if (t.contains("/")) {
            int i = t.indexOf('/');
            String provider = t.substring(0, i).trim();
            String model = t.substring(i + 1).trim();
            if (!provider.isEmpty() && !model.isEmpty()) return new NaruModelKey(provider, model);
        }
        return null;
    }

    /** Whether a failure is safe to retry on the next model in the chain. */
    public static boolean isRetryable(Throwable error) {
        Throwable t = error;
        int guard = 0;
        while (t != null && guard++ < 10) {
            if (t instanceof NaruModelRetryableException) return true;
            if (t instanceof NaruModelDeniedException || t instanceof NaruInvalidHistoryException) return false;
            String msg = String.valueOf(t.getMessage()).toLowerCase(Locale.ROOT);
            if (msg.contains("permission denied") || msg.contains("not allowed")
                    || msg.contains("budget cap") || msg.contains("invalid history")
                    || msg.contains("cancel") || msg.contains("interrupt")) {
                return false;
            }
            if (msg.contains("failed to communicate") || msg.contains("timeout") || msg.contains("timed out")
                    || msg.contains("429") || msg.contains("rate limit") || msg.contains("503")
                    || msg.contains("temporarily") || msg.contains("overload")) {
                return true;
            }
            if (t.getClass().getSimpleName().toLowerCase(Locale.ROOT).contains("timeout")) return true;
            t = t.getCause();
        }
        return false;
    }
}
