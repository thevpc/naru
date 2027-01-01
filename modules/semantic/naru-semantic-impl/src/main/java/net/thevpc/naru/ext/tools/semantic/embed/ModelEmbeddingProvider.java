package net.thevpc.naru.ext.tools.semantic.embed;

import net.thevpc.naru.api.model.NaruEmbeddingProtocol;
import net.thevpc.naru.api.model.NaruEmbeddingRequest;
import net.thevpc.naru.api.model.NaruEmbeddingResponse;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.ext.tools.semantic.spi.EmbeddingProvider;

import java.util.List;

/** Embedding provider backed by a NARU model provider's embedding protocol. */
public final class ModelEmbeddingProvider implements EmbeddingProvider {
    private final NaruModelConfig config;
    private final NaruEmbeddingProtocol protocol;
    private final NaruModelContext context;

    public ModelEmbeddingProvider(NaruModelConfig config, NaruEmbeddingProtocol protocol, NaruModelContext context) {
        if (config == null) throw new IllegalArgumentException("model config is required");
        if (protocol == null) throw new IllegalArgumentException("embedding protocol is required");
        this.config = config;
        this.protocol = protocol;
        this.context = context;
    }

    public NaruModelConfig config() {
        return config;
    }

    @Override
    public String name() {
        return "model:" + config.key();
    }

    @Override
    public float[] embed(String text) {
        String input = text == null ? "" : text;
        NaruEmbeddingResponse response;
        try {
            response = protocol.embed(new NaruEmbeddingRequest(List.of(input)), context);
        } catch (RuntimeException e) {
            throw new IllegalStateException("embedding call failed for " + config.key() + ": " + e.getMessage(), e);
        }
        if (response == null) {
            throw new IllegalStateException("embedding provider " + config.key() + " returned no response");
        }
        double[][] vectors = response.vectors();
        if (vectors == null || vectors.length == 0 || vectors[0] == null || vectors[0].length == 0) {
            throw new IllegalStateException("embedding provider " + config.key() + " returned no vector");
        }
        double[] src = vectors[0];
        float[] out = new float[src.length];
        for (int i = 0; i < src.length; i++) {
            double v = src[i];
            if (Double.isNaN(v) || Double.isInfinite(v)) {
                throw new IllegalStateException("embedding provider " + config.key()
                        + " returned a non-finite value at index " + i);
            }
            out[i] = (float) v;
        }
        return out;
    }
}
