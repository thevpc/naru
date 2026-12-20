package net.thevpc.naru.ext.models.openai;

import net.thevpc.naru.api.model.AbstractNaruModelProvider;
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
import net.thevpc.nuts.util.NBlankable;
import net.thevpc.nuts.util.NOptional;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * OpenAI-compatible embeddings wire: {@code POST {base}/embeddings} with a batched
 * {@code input} array and {@code Authorization: Bearer}. Used by generic endpoints,
 * OpenAI and every provider speaking the OpenAI wire.
 */
public class NaruOpenAiEmbeddingProtocol implements NaruEmbeddingProtocol {
    private final AbstractNaruModelProvider provider;
    private final NaruModelConfig model;
    private final String baseUrl;

    public NaruOpenAiEmbeddingProtocol(AbstractNaruModelProvider provider, NaruModelConfig model, String baseUrl) {
        this.provider = provider;
        this.model = model;
        this.baseUrl = baseUrl;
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
        String url = baseUrl == null ? provider.configValue("url", context).orElse("http://localhost:11434/v1") : baseUrl;
        NHttpClient http = NHttpClient.of()
                .connectTimeout(connect)
                .baseUri(url);
        NHttpRequest httpRequest = http.POST("embeddings")
                .timeout(read)
                .jsonRequestBody(body);
        NOptional<String> apiKey = provider.apiKey(context);
        if (apiKey.isPresent() && !NBlankable.isBlank(apiKey.get())) {
            httpRequest.authorizationBearer(apiKey.get());
        }
        NHttpResponse response = httpRequest.run();
        if (!response.isOk()) {
            String err = response.contentAsString();
            if (err == null) {
                err = "";
            }
            if (err.length() > 300) {
                err = err.substring(0, 300) + "...";
            }
            throw new IllegalStateException("embedding request failed with HTTP " + response.intStatusCode() + ": " + err);
        }
        NElement root = NElementReader.ofJson().read(response.contentAsString());
        NObjectElement rootObj = root.asObject().get();
        NArrayElement data = rootObj.getArray("data").orNull();
        if (data == null) {
            return new NaruEmbeddingResponse(new double[0][], request.dimensions(), model.model(), 0, 0);
        }
        double[][] vectors = new double[data.size()][];
        int i = 0;
        for (NElement item : data) {
            NObjectElement obj = item.asObject().get();
            NArrayElement emb = obj.getArray("embedding").orNull();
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
        String actualModel = rootObj.getStringValue("model").orElse(model.model());
        Integer dimension = vectors.length == 0 ? request.dimensions() : Integer.valueOf(vectors[0].length);
        NObjectElement usage = rootObj.getObject("usage").orNull();
        int promptTokens = usage == null ? 0 : usage.getIntValue("prompt_tokens").orElse(0);
        int totalTokens = usage == null ? promptTokens : usage.getIntValue("total_tokens").orElse(promptTokens);
        return new NaruEmbeddingResponse(vectors, dimension, actualModel, promptTokens, totalTokens);
    }
}
