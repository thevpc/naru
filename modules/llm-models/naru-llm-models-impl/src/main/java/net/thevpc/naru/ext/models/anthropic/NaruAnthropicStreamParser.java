package net.thevpc.naru.ext.models.anthropic;

import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruResponse;
import net.thevpc.naru.api.model.NaruStreamHandler;
import net.thevpc.naru.api.model.NaruStreamPipeline;
import net.thevpc.naru.api.model.NaruThinkingTagParser;
import net.thevpc.naru.api.model.NaruThinkingTags;
import net.thevpc.naru.api.model.NaruToolCall;
import net.thevpc.naru.ext.models.openai.NaruOpenAiResponseParser;
import net.thevpc.naru.ext.models.stream.NaruSseResponseParser;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.util.NBlankable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Turns the Anthropic Messages {@code text/event-stream} into the same chunks and final
 * {@link NaruResponse} the batch parser produces.
 *
 * <p>Anthropic sends typed events ({@code message_start}, {@code content_block_delta},
 * {@code message_delta}, {@code message_stop}); text, native thinking, and tool-use input
 * fragments arrive on different delta types. Usage comes in {@code message_start} for input
 * tokens and in {@code message_delta} for final output tokens, with reasoning token breakdown
 * under {@code usage.output_tokens_details.thinking_tokens} when reported.
 */
public class NaruAnthropicStreamParser extends NaruSseResponseParser {

    private static final class ToolBlock {
        final String id;
        final String name;
        final StringBuilder json = new StringBuilder();
        NElement initialInput;

        ToolBlock(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    private final NaruStreamHandler handler;
    private final NaruStreamPipeline pipeline;
    private final Map<Integer, ToolBlock> toolBlocks = new LinkedHashMap<>();

    private boolean done;
    private boolean deliveredContent;
    private String stopReason;
    private int inputTokens = -1;
    private int outputTokens = -1;
    private int cacheCreationTokens = -1;
    private int cacheReadTokens = -1;
    private boolean cacheReported;
    private int thinkingTokens = -1;

    public NaruAnthropicStreamParser(String provider, NaruStreamHandler handler, NaruModelConfig model) {
        this.handler = handler;
        NaruThinkingTags tags = model == null ? null : model.thinkingTags();
        this.pipeline = new NaruStreamPipeline(provider, handler,
                tags == null ? new NaruThinkingTagParser().tags() : tags);
    }

    @Override
    public boolean onEvent(String name, String data) {
        if (done || data == null) {
            return !done;
        }
        if (NBlankable.isBlank(data)) {
            return true;
        }
        NElement element;
        try {
            element = NElementReader.ofJson().read(data);
        } catch (Exception e) {
            return true;
        }
        if (!element.isAnyObject()) {
            return true;
        }
        NObjectElement root = element.asObject().get();
        String type = root.getStringValue("type").orElse(name == null ? "" : name);
        switch (type) {
            case "message_start" -> {
                NObjectElement message = root.getObject("message").orNull();
                if (message != null) {
                    acceptUsage(message.getObject("usage").orNull());
                    String sr = message.getStringValue("stop_reason").orNull();
                    if (!NBlankable.isBlank(sr)) stopReason = sr;
                }
            }
            case "content_block_start" -> acceptBlockStart(root);
            case "content_block_delta" -> acceptBlockDelta(root);
            case "content_block_stop" -> {
                // fragments are assembled at finish; nothing to emit here
            }
            case "message_delta" -> {
                NObjectElement delta = root.getObject("delta").orNull();
                if (delta != null) {
                    String sr = delta.getStringValue("stop_reason").orNull();
                    if (!NBlankable.isBlank(sr)) stopReason = sr;
                }
                acceptUsage(root.getObject("usage").orNull());
            }
            case "message_stop" -> {
                done = true;
                return false;
            }
            case "ping" -> {
                // heartbeat
            }
            default -> {
                // unknown/forward-compatible event: ignore rather than lose the answer
            }
        }
        return !done;
    }

    private void acceptBlockStart(NObjectElement root) {
        int index = root.getIntValue("index").orElse(0);
        NObjectElement block = root.getObject("content_block").orNull();
        if (block == null) return;
        String type = block.getStringValue("type").orElse("");
        if ("tool_use".equals(type)) {
            ToolBlock tb = new ToolBlock(
                    block.getStringValue("id").orNull(),
                    block.getStringValue("name").orNull());
            NElement input = block.get("input").orNull();
            if (input != null && !input.isNull()) tb.initialInput = input;
            toolBlocks.put(index, tb);
            deliveredContent = true;
        } else if ("text".equals(type)) {
            String text = block.getStringValue("text").orNull();
            if (text != null && !text.isEmpty()) {
                deliveredContent = true;
                pipeline.feed(text);
            }
        } else if ("thinking".equals(type)) {
            String text = block.getStringValue("thinking").orNull();
            if (text != null && !text.isEmpty()) {
                deliveredContent = true;
                pipeline.feedNativeThinking(text);
            }
        }
    }

    private void acceptBlockDelta(NObjectElement root) {
        int index = root.getIntValue("index").orElse(0);
        NObjectElement delta = root.getObject("delta").orNull();
        if (delta == null) return;
        String type = delta.getStringValue("type").orElse("");
        switch (type) {
            case "text_delta" -> {
                String text = delta.getStringValue("text").orNull();
                if (text != null && !text.isEmpty()) {
                    deliveredContent = true;
                    pipeline.feed(text);
                }
            }
            case "thinking_delta" -> {
                String text = delta.getStringValue("thinking").orNull();
                if (text != null && !text.isEmpty()) {
                    deliveredContent = true;
                    pipeline.feedNativeThinking(text);
                }
            }
            case "input_json_delta" -> {
                String partial = delta.getStringValue("partial_json").orNull();
                ToolBlock tb = toolBlocks.get(index);
                if (tb != null && partial != null) {
                    tb.json.append(partial);
                    deliveredContent = true;
                }
            }
            case "signature_delta" -> {
                // opaqueness of a thinking block; not conversation text
            }
            default -> {
                // unknown delta: ignore
            }
        }
    }

    private void acceptUsage(NObjectElement usage) {
        if (usage == null) return;
        if (usage.get("input_tokens").isPresent()) {
            inputTokens = usage.getIntValue("input_tokens").orElse(inputTokens);
        }
        if (usage.get("output_tokens").isPresent()) {
            outputTokens = usage.getIntValue("output_tokens").orElse(outputTokens);
        }
        if (usage.get("cache_creation_input_tokens").isPresent()) {
            cacheCreationTokens = usage.getIntValue("cache_creation_input_tokens").orElse(cacheCreationTokens);
        }
        if (usage.get("cache_read_input_tokens").isPresent()) {
            cacheReadTokens = usage.getIntValue("cache_read_input_tokens").orElse(cacheReadTokens);
        }
        cacheReported |= cacheCreationTokens >= 0 || cacheReadTokens >= 0;
        NObjectElement details = usage.getObject("output_tokens_details").orNull();
        if (details != null) {
            int thinking = details.getIntValue("thinking_tokens").orElse(-1);
            if (thinking >= 0) thinkingTokens = thinking;
        }
    }

    @Override
    public NaruResponse finish(boolean interrupted) {
        if (thinkingTokens >= 0) {
            pipeline.thinkingTokens(thinkingTokens);
        }
        NaruMessage message = pipeline.finish(interrupted);
        List<NaruToolCall> calls = new ArrayList<>();
        for (ToolBlock tb : toolBlocks.values()) {
            if (NBlankable.isBlank(tb.name)) continue;
            Map<String, NElement> args;
            if (tb.json.length() > 0) {
                NElement parsed;
                try {
                    parsed = NElementReader.ofJson().read(tb.json.toString());
                } catch (Exception e) {
                    parsed = NElement.ofString(tb.json.toString());
                }
                args = NaruOpenAiResponseParser.parseArguments(parsed);
            } else {
                args = NaruOpenAiResponseParser.parseArguments(tb.initialInput);
            }
            calls.add(new NaruToolCall(
                    tb.id != null && !tb.id.isBlank() ? tb.id : UUID.randomUUID().toString(),
                    tb.name, args));
        }
        if (!calls.isEmpty()) {
            message = NaruMessage.assistantWithToolCalls(
                            message.getFilteredContent() == null ? "" : message.getFilteredContent(), calls)
                    .setThinkingSegments(message.getThinkingSegments());
        }
        NaruResponse response = new NaruResponse();
        response.setMessage(message);
        response.setStopReason(stopReason);
        response.setDone(!interrupted && ("end_turn".equals(stopReason)
                || "stop_sequence".equals(stopReason) || "tool_use".equals(stopReason)));
        if (inputTokens >= 0 || outputTokens >= 0 || cacheReported) {
            int cacheWrite = Math.max(0, cacheCreationTokens);
            int cacheRead = Math.max(0, cacheReadTokens);
            int prompt = Math.max(0, inputTokens) + cacheWrite + cacheRead;
            int output = Math.max(0, outputTokens);
            response.setPromptTokens(prompt);
            response.setEvalTokens(output);
            response.setTotalTokens(prompt + output);
            if (cacheReported) {
                response.setCacheWriteTokens(cacheWrite);
                response.setCacheReadTokens(cacheRead);
            }
        }
        response.setThinkingTokens(thinkingTokens);
        return response;
    }

    @Override
    public boolean hasDeliveredContent() {
        return deliveredContent;
    }

    @Override
    public boolean isCancelled() {
        return handler != null && handler.isCancelled();
    }
}
