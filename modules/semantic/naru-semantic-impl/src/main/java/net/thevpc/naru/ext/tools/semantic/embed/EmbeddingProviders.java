package net.thevpc.naru.ext.tools.semantic.embed;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.model.NaruEmbeddingProtocol;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruModelKey;
import net.thevpc.naru.api.model.NaruModelProvider;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.ext.tools.semantic.memory.NaruMemoryStore;
import net.thevpc.naru.ext.tools.semantic.spi.EmbeddingProvider;
import net.thevpc.nuts.util.NOptional;

/**
 * Resolves the embedding backend for a task from {@code naru.memory.embedding}:
 * {@code tfidf} (default), {@code none/off/false} (disabled), or a model key such as
 * {@code openai/text-embedding-3-small} / a registered model name using the provider's
 * native {@link NaruEmbeddingProtocol}.
 */
public final class EmbeddingProviders {
    private EmbeddingProviders() {
    }

    public static EmbeddingProvider forTask(NaruTask task) {
        String setting = NaruTaskConfig.getString(task, NaruMemoryStore.EMBEDDING_ENV, "tfidf");
        String mode = setting == null ? "tfidf" : setting.trim();
        if (mode.isEmpty() || "tfidf".equalsIgnoreCase(mode) || "local".equalsIgnoreCase(mode)
                || "default".equalsIgnoreCase(mode)) {
            return new TfIdfEmbeddingProvider();
        }
        if ("none".equalsIgnoreCase(mode) || "off".equalsIgnoreCase(mode)
                || "false".equalsIgnoreCase(mode)) {
            return null;
        }
        String keyText = mode.startsWith("model:") ? mode.substring("model:".length()).trim() : mode;
        if (keyText.isEmpty()) {
            throw new IllegalStateException("embedding model key is empty in " + NaruMemoryStore.EMBEDDING_ENV);
        }
        NaruSession session = task == null ? null : task.session();
        if (session == null) {
            throw new IllegalStateException("model embedding provider requires a session: " + keyText);
        }
        NaruModelConfig config;
        NOptional<NaruModelConfig> found = null;
        try {
            found = session.findModel(keyText);
        } catch (RuntimeException ignored) {
        }
        if (found != null && found.isPresent()) {
            config = found.get();
        } else {
            NOptional<NaruModelKey> parsed = NaruModelKey.parse(keyText);
            if (parsed == null || parsed.isEmpty()) {
                throw new IllegalStateException("cannot resolve embedding model: " + keyText);
            }
            config = new NaruModelConfig(parsed.get());
        }
        NaruModelProvider provider = session.registry().provider(config.provider()).orNull();
        if (provider == null) {
            throw new IllegalStateException("embedding model provider not found: " + config.provider());
        }
        NaruModelContext context = NaruModelContext.of(session);
        NOptional<NaruEmbeddingProtocol> protocol = provider.getEmbeddingProtocol(config, context);
        if (protocol == null || protocol.isEmpty()) {
            throw new IllegalStateException("provider '" + config.provider()
                    + "' does not expose embeddings for model '" + config.model() + "'");
        }
        return new ModelEmbeddingProvider(config, protocol.get(), context);
    }
}
