package net.thevpc.naru.ext.models.ollama;

import net.thevpc.naru.api.model.NaruEmbeddingProtocol;
import net.thevpc.naru.api.model.NaruEmbeddingRequest;
import net.thevpc.naru.api.model.NaruEmbeddingResponse;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.nuts.elem.NArrayElement;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.net.NHttpClient;
import net.thevpc.nuts.net.NHttpRequest;
import net.thevpc.nuts.net.NHttpResponse;
import net.thevpc.nuts.time.NDuration;
import net.thevpc.nuts.util.NOptional;

import java.util.LinkedHashMap;
import java.util.Map;

/** Ollama native embeddings wire: {@code POST {base}/api/embed} (batched {@code input}). */
public class NaruOllamaEmbeddingProtocol implements NaruEmbeddingProtocol {
    private final NaruOllamaProvider provider;
    private final NaruModelConfig model;

    public NaruOllamaEmbeddingProtocol(NaruOllamaProvider provider, NaruModelConfig model) {
        this.provider = provider;
        this.model = model;
    }

    @Override
    public NaruEmbeddingResponse embed(NaruEmbeddingRequest request, NaruModelContext context) {
        NDuration connect = provider.configValue("connectTimeout", context)
                .flatMap(NDuration::of).orElse(NDuration.ofSeconds(30));
        NDuration read = provider.configValue("readTimeout", context)
                .flatMap(NDuration::of)
                .orElseGetOptionalFrom(() -> provider.configValue("timeout", context).flatMap(NDuration::of))
                .orElse(NDuration.ofSeconds(120));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model.model());
        body.put("input", request.inputs());
        if (request.dimensions() != null) {
            body.put("dimensions", request.dimensions());
        }
        NHttpClient http = NHttpClient.of()
                .connectTimeout(connect)
                .baseUri(provider.baseUrl(context));
        NHttpRequest httpRequest = http.POST("api/embed")
                .timeout(read)
                .jsonRequestBody(body);
        NOptional<String> apiKey = provider.apiKey(context);
        if (apiKey.isPresent() && !apiKey.get().isBlank()) {
            httpRequest.authorizationBearer(apiKey.get());
        }
        NHttpResponse response = httpRequest.run();
        if (!response.isOk()) {
            throw new IllegalStateException("ollama embedding request failed with HTTP " + response.intStatusCode());
        }
        NElement root = NElementReader.ofJson().read(response.contentAsString());
        NObjectElement rootObj = root.asObject().get();
        NArrayElement list = rootObj.getArray("embeddings").orNull();
        if (list == null) {
            list = rootObj.getArray("data").orNull();
        }
        double[][] vectors = new double[list == null ? 0 : list.size()][];
        if (list != null) {
            int i = 0;
            for (NElement item : list) {
                NArrayElement emb;
                if (item.isArray()) {
                    emb = item.asArray().get();
                } else {
                    emb = item.asObject().get().getArray("embedding").orNull();
                }
                double[] vec = new double[emb == null ? 0 : emb.size()];
                if (emb != null) {
                    int j = 0;
                    for (NElement n : emb) {
                        Number num = n.asNumberValue().orNull();
                        vec[j++] = num == null ? 0d : num.doubleValue();
                    }
                }
                vectors[i++] = vec;
            }
        }
        Integer dimension = vectors.length == 0 ? request.dimensions() : Integer.valueOf(vectors[0].length);
        int promptTokens = rootObj.getIntValue("prompt_eval_count").orElse(0);
        String actualModel = rootObj.getStringValue("model").orElse(model.model());
        return new NaruEmbeddingResponse(vectors, dimension, actualModel, promptTokens, promptTokens);
    }
}
