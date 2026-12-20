package net.thevpc.naru.ext.models.gemini;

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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Native Gemini embeddings wire: {@code POST {base}/v1beta/models/{model}:batchEmbedContents}.
 * Authenticates with the bare {@code x-goog-api-key} header like the native chat wire.
 */
public class NaruGeminiEmbeddingProtocol implements NaruEmbeddingProtocol {
    private final NaruGeminiProvider provider;
    private final NaruModelConfig model;

    public NaruGeminiEmbeddingProtocol(NaruGeminiProvider provider, NaruModelConfig model) {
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
        String modelName = model.model();
        String resource = modelName.startsWith("models/") ? modelName : "models/" + modelName;
        List<Map<String, Object>> requests = new ArrayList<>();
        for (String input : request.inputs()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("model", resource);
            Map<String, Object> content = new LinkedHashMap<>();
            Map<String, Object> part = new LinkedHashMap<>();
            part.put("text", input == null ? "" : input);
            content.put("parts", List.of(part));
            item.put("content", content);
            if (request.dimensions() != null) {
                item.put("outputDimensionality", request.dimensions());
            }
            requests.add(item);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("requests", requests);
        NHttpClient http = NHttpClient.of()
                .connectTimeout(connect)
                .baseUri(nativeBaseUrl(context));
        NHttpRequest httpRequest = http.POST(resource + ":batchEmbedContents")
                .timeout(read)
                .jsonRequestBody(body);
        NOptional<String> apiKey = provider.apiKey(context);
        if (apiKey.isPresent() && !NBlankable.isBlank(apiKey.get())) {
            httpRequest.header("x-goog-api-key", apiKey.get());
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
            throw new IllegalStateException("gemini embedding request failed with HTTP " + response.intStatusCode() + ": " + err);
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
                    NObjectElement obj = item.asObject().orNull();
                    emb = obj == null ? null : obj.getArray("values").orNull();
                    if (emb == null && obj != null) {
                        emb = obj.getArray("embedding").orNull();
                    }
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
        NObjectElement usage = rootObj.getObject("usageMetadata").orNull();
        int promptTokens = usage == null ? 0 : usage.getIntValue("promptTokenCount").orElse(0);
        return new NaruEmbeddingResponse(vectors, dimension, modelName, promptTokens, promptTokens);
    }

    private String nativeBaseUrl(NaruModelContext context) {
        String u = provider.configValue("url", context).orElse(NaruModelProtocolGeminiNative.DEFAULT_BASE_URL);
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        if (u.endsWith("/" + NaruModelProtocolGeminiNative.API_VERSION)) {
            return u;
        }
        if (u.endsWith("/" + NaruModelProtocolGeminiNative.API_VERSION + "/openai")) {
            return u.substring(0, u.length() - "/openai".length());
        }
        return u + "/" + NaruModelProtocolGeminiNative.API_VERSION;
    }
}
