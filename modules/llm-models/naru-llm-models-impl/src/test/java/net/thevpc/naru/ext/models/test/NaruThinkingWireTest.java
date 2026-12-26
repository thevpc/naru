package net.thevpc.naru.ext.models.test;

import net.thevpc.naru.api.model.*;
import net.thevpc.naru.ext.models.anthropic.NaruAnthropicRequestSerializer;
import net.thevpc.naru.ext.models.anthropic.NaruAnthropicStreamParser;
import net.thevpc.naru.ext.models.gemini.NaruGeminiNativeRequestSerializer;
import net.thevpc.naru.ext.models.gemini.NaruGeminiNativeStreamParser;
import net.thevpc.naru.ext.models.ollama.NaruModelProtocolOllamaNative;
import net.thevpc.naru.ext.models.ollama.NaruOllamaNativeRequestSerializer;
import net.thevpc.naru.ext.models.openai.NaruOpenAiRequestSerializer;
import net.thevpc.naru.ext.models.openai.NaruOpenAiStreamParser;
import net.thevpc.naru.ext.models.thinking.NaruChatTemplateEnableThinkingWire;
import net.thevpc.naru.ext.models.thinking.NaruChatTemplateThinkingWire;
import net.thevpc.naru.ext.models.thinking.NaruDeepSeekThinkingWire;
import net.thevpc.naru.ext.models.thinking.NaruKimiThinkingWire;
import net.thevpc.naru.ext.models.thinking.NaruOpenAiThinkingWire;
import net.thevpc.naru.ext.models.thinking.NaruOpenRouterThinkingWire;
import net.thevpc.naru.ext.models.thinking.NaruQwenThinkingWire;
import net.thevpc.naru.ext.models.thinking.NaruXaiThinkingWire;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NaruThinkingWireTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    private static NaruModelConfig model() {
        return new NaruModelConfig("openai", "test-model");
    }

    private static NaruThinkingCapability ladder(String def, String... levels) {
        return NaruThinkingCapability.builder()
                .reasoning(NaruThinkingCapability.Reasoning.OPTIONAL)
                .thinksByDefault(true).canDisable(true)
                .ladder(def, levels)
                .exposure(NaruThinkingCapability.Exposure.NATIVE).build();
    }

    private static NaruThinkingCapability toggle() {
        return NaruThinkingCapability.builder()
                .reasoning(NaruThinkingCapability.Reasoning.OPTIONAL)
                .thinksByDefault(true).canDisable(true)
                .thinking(NaruThinkingCapability.ThinkingKind.TOGGLE)
                .exposure(NaruThinkingCapability.Exposure.NATIVE).build();
    }

    private static NaruThinkingCapability withDepth(NaruThinkingCapability c, String def, String... levels) {
        return c.toBuilder().ladder(def, levels).build();
    }

    private static NaruThinkingRequest request(NaruThinkingSetting setting,
                                               NaruThinkingCapability capability) {
        return NaruThinkingResolver.resolve(setting, capability, NaruThinkingPolicy.LENIENT).request();
    }

    private static NaruModelRequest msgRequest(NaruThinkingSetting setting,
                                               NaruThinkingCapability capability) {
        NaruThinkingResolution r = NaruThinkingResolver.resolve(setting, capability,
                NaruThinkingPolicy.LENIENT);
        return new NaruModelRequest(List.of(NaruMessage.user("hi")), List.of(), new HashMap<>())
                .withThinkingResolution(r);
    }

    private static NObjectElement openAi(NaruThinkingSetting setting,
                                         NaruThinkingCapability capability,
                                         net.thevpc.naru.ext.models.thinking.NaruThinkingWire wire) {
        NElement body = new NaruOpenAiRequestSerializer(wire)
                .serialize(msgRequest(setting, capability), model(),
                        NaruModelContext.standalone(), false);
        return body.asObject().get();
    }

    @Test
    void openAiRankIsEffort() {
        NObjectElement body = openAi(NaruThinkingSetting.rank(NaruThinkingRank.HIGH),
                ladder("medium", "low", "medium", "high"), NaruOpenAiThinkingWire.INSTANCE);
        assertEquals("high", body.getStringValue("reasoning_effort").orElse(null));
    }

    @Test
    void openAiDefaultSendsNothing() {
        NObjectElement body = openAi(NaruThinkingSetting.DEFAULT,
                ladder("medium", "low", "medium", "high"), NaruOpenAiThinkingWire.INSTANCE);
        assertFalse(body.get("reasoning_effort").isPresent());
    }

    @Test
    void openRouterRankAndBudget() {
        NObjectElement level = openAi(NaruThinkingSetting.rank(NaruThinkingRank.MEDIUM),
                ladder("medium", "low", "medium", "high"), NaruOpenRouterThinkingWire.INSTANCE);
        assertEquals("medium", level.getObject("reasoning").get()
                .getStringValue("effort").orElse(null));

        NaruThinkingCapability budget = NaruThinkingCapability.builder()
                .reasoning(NaruThinkingCapability.Reasoning.OPTIONAL)
                .thinksByDefault(true).canDisable(true)
                .budget(0, 24576, 8192, true)
                .exposure(NaruThinkingCapability.Exposure.NATIVE).build();
        NObjectElement byBudget = openAi(NaruThinkingSetting.budget(2048), budget,
                NaruOpenRouterThinkingWire.INSTANCE);
        assertEquals(2048, byBudget.getObject("reasoning").get()
                .getIntValue("max_tokens").orElse(-1));
    }

    @Test
    void qwenToggle() {
        NObjectElement body = openAi(NaruThinkingSetting.OFF, toggle(),
                NaruQwenThinkingWire.INSTANCE);
        assertEquals(Boolean.FALSE, body.getBooleanValue("enable_thinking").orElse(null));
    }

    @Test
    void ollamaDefaultOmitsThinkAndRankUsesString() {
        NaruModelRequest empty = msgRequest(NaruThinkingSetting.DEFAULT, toggle());
        NObjectElement omitted = new NaruOllamaNativeRequestSerializer()
                .serialize(empty, model(), NaruModelContext.standalone(), false).asObject().get();
        assertFalse(omitted.get("think").isPresent());

        NaruThinkingCapability gptOss = withDepth(toggle(), "medium", "low", "medium", "high");
        NaruModelRequest ranked = msgRequest(NaruThinkingSetting.rank(NaruThinkingRank.HIGH), gptOss);
        Map<String, NElement> env = new HashMap<>(ranked.env());
        // this is what the protocol publishes after composing the axes
        env.put(NaruModelProtocolOllamaNative.THINK_ENV, NElement.ofString("high"));
        env.put(NaruModelProtocolOllamaNative.THINK_LEVEL_ENV, NElement.ofBoolean(true));
        ranked = ranked.withEnv(env);
        NObjectElement body = new NaruOllamaNativeRequestSerializer()
                .serialize(ranked, model(), NaruModelContext.standalone(), false).asObject().get();
        assertEquals("high", body.getStringValue("think").orElse(null));
    }

    @Test
    void geminiBudgetZeroDynamicAndLevel() {
        NaruModelConfig gemini = new NaruModelConfig("gemini", "gemini-2.5-pro");
        NaruThinkingCapability budget = NaruThinkingCapability.builder()
                .reasoning(NaruThinkingCapability.Reasoning.OPTIONAL)
                .thinksByDefault(true).canDisable(true)
                .budget(0, 24576, 8192, true)
                .exposure(NaruThinkingCapability.Exposure.SUMMARY).build();
        NObjectElement off = new NaruGeminiNativeRequestSerializer()
                .serialize(msgRequest(NaruThinkingSetting.OFF, budget), gemini,
                        NaruModelContext.standalone(), NaruCachePlanView.none()).asObject().get();
        assertEquals(0, off.getObject("generationConfig").get()
                .getObject("thinkingConfig").get().getIntValue("thinkingBudget").orElse(-1));

        NObjectElement auto = new NaruGeminiNativeRequestSerializer()
                .serialize(msgRequest(NaruThinkingSetting.AUTO, budget), gemini,
                        NaruModelContext.standalone(), NaruCachePlanView.none()).asObject().get();
        assertEquals(-1, auto.getObject("generationConfig").get()
                .getObject("thinkingConfig").get().getIntValue("thinkingBudget").orElse(-2));

        NaruThinkingCapability levels = NaruThinkingCapability.builder()
                .reasoning(NaruThinkingCapability.Reasoning.ALWAYS)
                .thinksByDefault(true).canDisable(false)
                .ladder("high", "low", "high")
                .exposure(NaruThinkingCapability.Exposure.SUMMARY).build();
        NObjectElement level = new NaruGeminiNativeRequestSerializer()
                .serialize(msgRequest(NaruThinkingSetting.rank(NaruThinkingRank.HIGH), levels),
                        new NaruModelConfig("gemini", "gemini-3-pro"),
                        NaruModelContext.standalone(), NaruCachePlanView.none()).asObject().get();
        assertEquals("high", level.getObject("generationConfig").get()
                .getObject("thinkingConfig").get().getStringValue("thinkingLevel").orElse(null));
    }

    @Test
    void anthropicOffDisablesWithoutSideEffects() {
        NaruModelConfig model = new NaruModelConfig("anthropic", "claude")
                .withTemperature(0.2f).withMaxTokens(1024);
        NaruThinkingCapability budget = NaruThinkingCapability.builder()
                .reasoning(NaruThinkingCapability.Reasoning.OPTIONAL)
                .thinksByDefault(false).canDisable(true)
                .thinking(NaruThinkingCapability.ThinkingKind.TOGGLE)
                .budget(1024, 32768, 8192, false)
                .exposure(NaruThinkingCapability.Exposure.SUMMARY).build();
        NObjectElement body = new NaruAnthropicRequestSerializer()
                .serialize(msgRequest(NaruThinkingSetting.OFF, budget), model,
                        NaruModelContext.standalone(), NaruCachePlanView.none()).asObject().get();
        assertEquals("disabled", body.getObject("thinking").get()
                .getStringValue("type").orElse(null));
        assertEquals(1024, body.getIntValue("max_tokens").orElse(-1));
        assertTrue(body.get("temperature").isPresent());
    }

    @Test
    void anthropicOnBudgetRaisesMaxAndDropsSampling() {
        NaruModelConfig model = new NaruModelConfig("anthropic", "claude")
                .withTemperature(0.2f).withMaxTokens(1024);
        NaruThinkingCapability budget = NaruThinkingCapability.builder()
                .reasoning(NaruThinkingCapability.Reasoning.OPTIONAL)
                .thinksByDefault(false).canDisable(true)
                .thinking(NaruThinkingCapability.ThinkingKind.TOGGLE)
                .budget(1024, 32768, 8192, false)
                .exposure(NaruThinkingCapability.Exposure.SUMMARY).build();
        NObjectElement body = new NaruAnthropicRequestSerializer()
                .serialize(msgRequest(NaruThinkingSetting.budget(8192), budget), model,
                        NaruModelContext.standalone(), NaruCachePlanView.none()).asObject().get();
        assertEquals(8192, body.getObject("thinking").get()
                .getIntValue("budget_tokens").orElse(-1));
        assertTrue(body.getIntValue("max_tokens").orElse(0) > 8192);
        assertFalse(body.get("temperature").isPresent());
    }

    @Test
    void anthropicAdaptiveEffortAndBetweenTools() {
        NaruModelConfig model = new NaruModelConfig("anthropic", "claude-sonnet-5-5");
        NaruThinkingCapability modes = NaruThinkingCapability.builder()
                .reasoning(NaruThinkingCapability.Reasoning.ALWAYS)
                .thinksByDefault(true).canDisable(true)
                .modes("adaptive", "adaptive", "between_tools")
                .depthScope(NaruThinkingCapability.Scope.WHOLE_RESPONSE)
                .ladder("high", "low", "medium", "high", "xhigh", "max")
                .exposure(NaruThinkingCapability.Exposure.SUMMARY)
                .wire("anthropic-between-tools").build();
        NObjectElement effort = new NaruAnthropicRequestSerializer()
                .serialize(msgRequest(NaruThinkingSetting.rank(NaruThinkingRank.MAX), modes), model,
                        NaruModelContext.standalone(), NaruCachePlanView.none()).asObject().get();
        assertEquals("adaptive", effort.getObject("thinking").get()
                .getStringValue("type").orElse(null));
        assertEquals("max", effort.getObject("output_config").get()
                .getStringValue("effort").orElse(null));

        NObjectElement off = new NaruAnthropicRequestSerializer()
                .serialize(msgRequest(NaruThinkingSetting.OFF, modes), model,
                        NaruModelContext.standalone(), NaruCachePlanView.none()).asObject().get();
        assertEquals("between_tools", off.getObject("thinking").get()
                .getStringValue("type").orElse(null));
    }

    @Test
    void deepSeekOffAndRank() {
        NaruThinkingCapability c = withDepth(toggle(), "high", "low", "high", "max");
        NObjectElement off = openAi(NaruThinkingSetting.OFF, c, NaruDeepSeekThinkingWire.INSTANCE);
        assertEquals("disabled", off.getObject("thinking").get()
                .getStringValue("type").orElse(null));
        NObjectElement max = openAi(NaruThinkingSetting.rank(NaruThinkingRank.MAX), c,
                NaruDeepSeekThinkingWire.INSTANCE);
        assertEquals("enabled", max.getObject("thinking").get()
                .getStringValue("type").orElse(null));
        assertEquals("max", max.getStringValue("reasoning_effort").orElse(null));
    }

    @Test
    void xaiRemovesStopWhileReasoning() {
        NaruModelConfig model = new NaruModelConfig("xai", "grok-4.7")
                .withStop(List.of("STOP"));
        NaruThinkingCapability c = NaruThinkingCapability.builder()
                .reasoning(NaruThinkingCapability.Reasoning.ALWAYS)
                .thinksByDefault(true).canDisable(false)
                .ladder("high", "low", "medium", "high", "xhigh")
                .exposure(NaruThinkingCapability.Exposure.NATIVE).build();
        NaruThinkingResolution r = NaruThinkingResolver.resolve(
                NaruThinkingSetting.rank(NaruThinkingRank.HIGH), c, NaruThinkingPolicy.LENIENT);
        NaruModelRequest request = new NaruModelRequest(List.of(NaruMessage.user("hi")),
                List.of(), new HashMap<>()).withThinkingResolution(r);
        NObjectElement body = new NaruOpenAiRequestSerializer(NaruXaiThinkingWire.INSTANCE)
                .serialize(request, model, NaruModelContext.standalone(), false).asObject().get();
        assertFalse(body.get("stop").isPresent());
        assertEquals("high", body.getStringValue("reasoning_effort").orElse(null));
    }

    @Test
    void kimiToggleAndChatTemplateWires() {
        NObjectElement kimi = openAi(NaruThinkingSetting.OFF, toggle(), NaruKimiThinkingWire.INSTANCE);
        assertEquals("disabled", kimi.getObject("thinking").get()
                .getStringValue("type").orElse(null));

        NObjectElement nim = openAi(NaruThinkingSetting.OFF, toggle(),
                NaruChatTemplateThinkingWire.INSTANCE);
        assertEquals(Boolean.FALSE, nim.getObject("chat_template_kwargs").get()
                .getBooleanValue("thinking").orElse(null));

        NObjectElement llama = openAi(NaruThinkingSetting.rank(NaruThinkingRank.HIGH), toggle(),
                NaruChatTemplateEnableThinkingWire.INSTANCE);
        assertEquals(Boolean.TRUE, llama.getObject("chat_template_kwargs").get()
                .getBooleanValue("enable_thinking").orElse(null));
    }

    @Test
    void deepSeekReplaysReasoningContentWhenConfigured() {
        NaruMessage assistant = NaruMessage.assistant("answer").setThinking("the reasoning");
        NaruModelRequest request = new NaruModelRequest(
                List.of(NaruMessage.user("hi"), assistant), List.of(), new HashMap<>());
        NObjectElement body = new NaruOpenAiRequestSerializer(
                NaruDeepSeekThinkingWire.INSTANCE, true)
                .serialize(request, new NaruModelConfig("deepseek", "deepseek-v4-pro"),
                        NaruModelContext.standalone(), false).asObject().get();
        NObjectElement second = body.getArray("messages").get().children().get(1).asObject().get();
        assertEquals("the reasoning", second.getStringValue("reasoning_content").orElse(null));
    }

    @Test
    void kimiK26ReplaysReasoningContentAndKeepsThinkingButK25DoesNotSendKeep() {
        NaruMessage assistant = NaruMessage.assistant("answer").setThinking("the reasoning");
        NaruModelRequest baseRequest = new NaruModelRequest(
                List.of(NaruMessage.user("hi"), assistant), List.of(), new HashMap<>());
        NaruThinkingResolution enabled = NaruThinkingResolver.resolve(
                NaruThinkingSetting.rank(NaruThinkingRank.HIGH), toggle(), NaruThinkingPolicy.LENIENT);
        NaruModelRequest request = baseRequest.withThinkingResolution(enabled);
        NObjectElement k26 = new NaruOpenAiRequestSerializer(
                NaruKimiThinkingWire.INSTANCE, true)
                .serialize(request, new NaruModelConfig("kimi", "kimi-k2.6"),
                        NaruModelContext.standalone(), false).asObject().get();
        NObjectElement second = k26.getArray("messages").get().children().get(1).asObject().get();
        assertEquals("the reasoning", second.getStringValue("reasoning_content").orElse(null));
        assertEquals("all", k26.getObject("thinking").get().getStringValue("keep").orElse(null));
        assertEquals("enabled", k26.getObject("thinking").get().getStringValue("type").orElse(null));

        NObjectElement k25 = new NaruOpenAiRequestSerializer(
                NaruKimiThinkingWire.INSTANCE, true)
                .serialize(request, new NaruModelConfig("kimi", "kimi-k2.5"),
                        NaruModelContext.standalone(), false).asObject().get();
        assertFalse(k25.getObject("thinking").get().get("keep").isPresent(),
                "K2.5 does not support thinking.keep");
    }

    @Test
    void defaultThinkingWritesNoProviderField() {
        NaruThinkingResolution def = NaruThinkingResolver.resolve(
                NaruThinkingSetting.DEFAULT, toggle(), NaruThinkingPolicy.LENIENT);
        NaruModelRequest request = new NaruModelRequest(
                List.of(NaruMessage.user("hi")), List.of(), new HashMap<>()).withThinkingResolution(def);
        for (NaruModelConfig model : List.of(
                new NaruModelConfig("kimi", "kimi-k2.6"),
                new NaruModelConfig("deepseek", "deepseek-v4-pro"),
                new NaruModelConfig("nvidia", "qwen/qwen4-35b-a3b"))) {
            for (net.thevpc.naru.ext.models.thinking.NaruThinkingWire wire : List.of(
                    NaruKimiThinkingWire.INSTANCE, NaruDeepSeekThinkingWire.INSTANCE,
                    NaruChatTemplateEnableThinkingWire.INSTANCE,
                    NaruChatTemplateThinkingWire.INSTANCE)) {
                NObjectElement body = new NaruOpenAiRequestSerializer(wire)
                        .serialize(request, model, NaruModelContext.standalone(), false).asObject().get();
                assertFalse(body.get("thinking").isPresent(), model + " via " + wire);
                assertFalse(body.get("chat_template_kwargs").isPresent(), model + " via " + wire);
            }
        }
    }

    @Test
    void genericOpenAiDoesNotInventReasoningContent() {
        NaruMessage assistant = NaruMessage.assistant("answer").setThinking("the reasoning");
        NaruModelRequest request = new NaruModelRequest(
                List.of(NaruMessage.user("hi"), assistant), List.of(), new HashMap<>());
        NObjectElement body = new NaruOpenAiRequestSerializer()
                .serialize(request, new NaruModelConfig("openai", "gpt-5"),
                        NaruModelContext.standalone(), false).asObject().get();
        NObjectElement second = body.getArray("messages").get().children().get(1).asObject().get();
        assertFalse(second.get("reasoning_content").isPresent());
    }

    @Test
    void openAiStreamingFinalUsageCarriesReasoningTokens() {
        NaruOpenAiStreamParser parser = new NaruOpenAiStreamParser("openai", null,
                new NaruModelConfig("openai", "gpt-5"));
        assertTrue(parser.onEvent("data",
                "{\"choices\":[],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":40,"
                        + "\"total_tokens\":50,\"completion_tokens_details\":{\"reasoning_tokens\":30}}}"));
        assertEquals(30, parser.finish(false).getThinkingTokens());
    }

    @Test
    void anthropicStreamingFinalUsageCarriesThinkingTokensAndCache() {
        NaruAnthropicStreamParser parser = new NaruAnthropicStreamParser("anthropic", null,
                new NaruModelConfig("anthropic", "claude"));
        assertTrue(parser.onEvent("message_start",
                "{\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":10,"
                        + "\"output_tokens\":1,\"cache_creation_input_tokens\":2,"
                        + "\"cache_read_input_tokens\":3}}}"));
        assertTrue(parser.onEvent("content_block_start",
                "{\"type\":\"content_block_start\",\"index\":0,"
                        + "\"content_block\":{\"type\":\"thinking\",\"thinking\":\"\"}}"));
        assertTrue(parser.onEvent("content_block_delta",
                "{\"type\":\"content_block_delta\",\"index\":0,"
                        + "\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"why\"}}"));
        assertTrue(parser.onEvent("content_block_start",
                "{\"type\":\"content_block_start\",\"index\":1,"
                        + "\"content_block\":{\"type\":\"text\",\"text\":\"\"}}"));
        assertTrue(parser.onEvent("content_block_delta",
                "{\"type\":\"content_block_delta\",\"index\":1,"
                        + "\"delta\":{\"type\":\"text_delta\",\"text\":\"hello\"}}"));
        assertTrue(parser.onEvent("message_delta",
                "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},"
                        + "\"usage\":{\"output_tokens\":40,"
                        + "\"output_tokens_details\":{\"thinking_tokens\":30}}}"));
        assertFalse(parser.onEvent("message_stop", "{\"type\":\"message_stop\"}"));

        NaruResponse response = parser.finish(false);
        assertEquals(30, response.getThinkingTokens());
        assertEquals(15, response.getPromptTokens(), "input includes cache write and cache read");
        assertEquals(40, response.getEvalTokens());
        assertEquals(55, response.getTotalTokens());
        assertEquals(2, response.getCacheWriteTokens());
        assertEquals(3, response.getCacheReadTokens());
        assertEquals("hello", response.getMessage().getFilteredContent());
        assertTrue(response.isDone());
        assertFalse(response.getMessage().getThinkingSegments().isEmpty(),
                "native thinking deltas are kept as reasoning");
        assertEquals(30L, response.getMessage().getThinkingSegments().get(0).tokenCountOrZero(),
                "the pipeline received the thinking count (once, before finish)");
    }

    @Test
    void anthropicStreamingWithoutThinkingLeavesItUnset() {
        NaruAnthropicStreamParser parser = new NaruAnthropicStreamParser("anthropic", null,
                new NaruModelConfig("anthropic", "claude"));
        assertTrue(parser.onEvent("message_start",
                "{\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":10,"
                        + "\"output_tokens\":1}}}"));
        assertTrue(parser.onEvent("content_block_delta",
                "{\"type\":\"content_block_delta\",\"index\":0,"
                        + "\"delta\":{\"type\":\"text_delta\",\"text\":\"hi\"}}"));
        assertTrue(parser.onEvent("message_delta",
                "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},"
                        + "\"usage\":{\"output_tokens\":4}}"));
        NaruResponse response = parser.finish(false);
        assertEquals(-1, response.getThinkingTokens());
        assertEquals(10, response.getPromptTokens());
        assertEquals(4, response.getEvalTokens());
    }

    @Test
    void anthropicSerializerAddsStreamFlagOnlyWhenStreaming() {
        NaruModelConfig model = new NaruModelConfig("anthropic", "claude");
        NaruAnthropicRequestSerializer serializer = new NaruAnthropicRequestSerializer();
        NObjectElement batch = serializer.serialize(msgRequest(NaruThinkingSetting.DEFAULT, toggle()), model,
                NaruModelContext.standalone(), NaruCachePlanView.none(), false).asObject().get();
        assertFalse(batch.get("stream").isPresent(), "batch body stays unchanged");
        NObjectElement streamed = serializer.serialize(msgRequest(NaruThinkingSetting.DEFAULT, toggle()), model,
                NaruModelContext.standalone(), NaruCachePlanView.none(), true).asObject().get();
        assertEquals(Boolean.TRUE, streamed.getBooleanValue("stream").orElse(null));
    }

    @Test
    void geminiStreamingFinalUsageCarriesThinkingTokensAndCache() {
        NaruGeminiNativeStreamParser parser = new NaruGeminiNativeStreamParser("gemini", null,
                new NaruModelConfig("gemini", "gemini-2.5-pro"));
        assertTrue(parser.onEvent("data",
                "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"hel\"}]}}]}"));
        assertTrue(parser.onEvent("data",
                "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"lo\"}]},"
                        + "\"finishReason\":\"STOP\"}],\"usageMetadata\":{"
                        + "\"promptTokenCount\":10,\"candidatesTokenCount\":20,"
                        + "\"thoughtsTokenCount\":30,\"totalTokenCount\":60,"
                        + "\"cachedContentTokenCount\":4}}"));
        NaruResponse response = parser.finish(false);
        assertEquals(30, response.getThinkingTokens());
        assertEquals(10, response.getPromptTokens());
        assertEquals(50, response.getEvalTokens(), "candidatesTokenCount excludes thoughts");
        assertEquals(60, response.getTotalTokens());
        assertEquals(4, response.getCacheReadTokens());
        assertEquals(0, response.getCacheWriteTokens());
        assertEquals("hello", response.getMessage().getFilteredContent());
        assertTrue(response.isDone());
    }

    @Test
    void geminiStreamingWithoutThinkingLeavesItUnset() {
        NaruGeminiNativeStreamParser parser = new NaruGeminiNativeStreamParser("gemini", null,
                new NaruModelConfig("gemini", "gemini-2.5-pro"));
        assertTrue(parser.onEvent("data",
                "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"hi\"}]},"
                        + "\"finishReason\":\"STOP\"}],\"usageMetadata\":{"
                        + "\"promptTokenCount\":10,\"candidatesTokenCount\":4,"
                        + "\"totalTokenCount\":14}}"));
        NaruResponse response = parser.finish(false);
        assertEquals(-1, response.getThinkingTokens());
        assertEquals(10, response.getPromptTokens());
        assertEquals(4, response.getEvalTokens());
    }

    @Test
    void openAiStreamingWithoutReasoningLeavesItUnset() {
        NaruOpenAiStreamParser parser = new NaruOpenAiStreamParser("openai", null,
                new NaruModelConfig("openai", "gpt-4o"));
        assertTrue(parser.onEvent("data",
                "{\"choices\":[],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":40,"
                        + "\"total_tokens\":50}}"));
        assertEquals(-1, parser.finish(false).getThinkingTokens());
    }
}
