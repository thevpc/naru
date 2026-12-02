package net.thevpc.naru.ext.models.ollama;

import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruModelRequest;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * The local-model knobs that decide whether a large Ollama model is usable for coding:
 * the context window actually requested, and how long the model stays resident.
 */
public class NaruOllamaNativeOptionsTest {

    @BeforeAll
    public static void setUp() {
        Nuts.require();
    }

    private static NElement body(NaruModelConfig model, Map<String, String> values) {
        NaruModelRequest request = new NaruModelRequest(
                List.of(NaruMessage.user("hi")), Collections.emptyList(), Map.of());
        return new NaruOllamaNativeRequestSerializer()
                .serialize(request, model, NaruModelContext.standalone(values), false);
    }

    private static long numCtx(NElement body) {
        return body.asObject().get().getObject("options").get()
                .getLongValue("num_ctx").orElse(-1L);
    }

    @Test
    public void theConfiguredContextLengthWinsOverEverything() {
        NElement body = body(new NaruModelConfig("ollama", "qwen3.8:27b").withContextLength(131072L),
                Map.of("ollama.numCtx", "4096"));
        Assertions.assertEquals(131072, numCtx(body));
    }

    @Test
    public void aSessionOverrideRaisesTheDefaultWindow() {
        NElement body = body(new NaruModelConfig("ollama", "qwen3.8:27b"),
                Map.of("ollama.numCtx", "65536"));
        Assertions.assertEquals(65536, numCtx(body),
                "a 128 GB machine can afford a longer window than the built-in default");
    }

    @Test
    public void withoutAConfigurationTheSafeDefaultIsStillUsed() {
        NElement body = body(new NaruModelConfig("ollama", "qwen3.8:27b"), Map.of());
        Assertions.assertEquals(NaruOllamaNativeRequestSerializer.DEFAULT_NUM_CTX, numCtx(body));
    }

    @Test
    public void keepAliveIsSentAtTheTopLevelOnlyWhenConfigured() {
        NElement configured = body(new NaruModelConfig("ollama", "qwen3.8:27b"),
                Map.of("ollama.keepAlive", "30m"));
        Assertions.assertEquals("30m", configured.asObject().get().getStringValue("keep_alive").orElse(null));
        Assertions.assertFalse(configured.asObject().get().getObject("options").get()
                        .get("keep_alive").isPresent(),
                "keep_alive is an Ollama request field, not a model option");

        NElement absent = body(new NaruModelConfig("ollama", "qwen3.8:27b"), Map.of());
        Assertions.assertFalse(absent.asObject().get().get("keep_alive").isPresent());

        NElement numeric = body(new NaruModelConfig("ollama", "qwen3.8:27b"),
                Map.of("ollama.keepAlive", "-1"));
        Assertions.assertEquals(-1L, numeric.asObject().get().getLongValue("keep_alive").orElse(0L),
                "a bare number is sent as a number, not as a duration string");
    }

    @Test
    public void malformedSettingsFallBackRatherThanBreakTheRequest() {
        NElement body = body(new NaruModelConfig("ollama", "qwen3.8:27b"),
                Map.of("ollama.numCtx", "many"));
        Assertions.assertEquals(NaruOllamaNativeRequestSerializer.DEFAULT_NUM_CTX, numCtx(body));
    }
}
