package net.thevpc.naru.ext.models.gemini;

import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruResponse;
import net.thevpc.naru.api.model.NaruStreamHandler;
import net.thevpc.naru.api.model.NaruStreamPipeline;
import net.thevpc.naru.api.model.NaruThinkingTagParser;
import net.thevpc.naru.api.model.NaruThinkingTags;
import net.thevpc.naru.api.model.NaruToolCall;
import net.thevpc.naru.ext.models.anthropic.NaruAnthropicResponseParser;
import net.thevpc.naru.ext.models.stream.NaruSseResponseParser;
import net.thevpc.nuts.elem.NArrayElement;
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
 * Parses the native Gemini {@code streamGenerateContent?alt=sse} event stream.
 *
 * <p>Each event is the same candidate/usage JSON shape as a batch {@code generateContent}
 * response, carrying a piece of text or a function call plus, on the final chunk, the
 * {@code usageMetadata}. {@code thoughtsTokenCount} is outside {@code candidatesTokenCount},
 * so output is normalized exactly as the batch parser normalizes it (candidates + thoughts).
 */
public class NaruGeminiNativeStreamParser extends NaruSseResponseParser {

    private final NaruStreamHandler handler;
    private final NaruStreamPipeline pipeline;
    private final List<NaruToolCall> toolCalls = new ArrayList<>();

    private boolean done;
    private boolean deliveredContent;
    private String stopReason;
    private boolean usageSeen;
    private int promptTokens = -1;
    private int candidatesTokens = -1;
    private int thoughtsTokens = -1;
    private int totalTokens = -1;
    private int cachedTokens = -1;
    private int thinkingTokens = -1;

    public NaruGeminiNativeStreamParser(String provider, NaruStreamHandler handler, NaruModelConfig model) {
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
        if ("[DONE]".equals(data.trim())) {
            done = true;
            return false;
        }
        NElement element;
        try {
            element = NElementReader.ofJson().read(data);
        } catch (Exception e) {
            return true;
        }
        if (element.isAnyObject()) {
            acceptRoot(element.asObject().get());
        } else if (element.isArray()) {
            NArrayElement arr = element.asArray().get();
            for (NElement item : arr.children()) {
                if (item.isAnyObject()) acceptRoot(item.asObject().get());
            }
        }
        return !done;
    }

    private void acceptRoot(NObjectElement root) {
        NObjectElement usage = root.getObject("usageMetadata").orNull();
        if (usage != null) {
            usageSeen = true;
            if (usage.get("promptTokenCount").isPresent()) {
                promptTokens = usage.getIntValue("promptTokenCount").orElse(promptTokens);
            }
            if (usage.get("candidatesTokenCount").isPresent()) {
                candidatesTokens = usage.getIntValue("candidatesTokenCount").orElse(candidatesTokens);
            }
            if (usage.get("totalTokenCount").isPresent()) {
                totalTokens = usage.getIntValue("totalTokenCount").orElse(totalTokens);
            }
            if (usage.get("thoughtsTokenCount").isPresent()) {
                int thoughts = usage.getIntValue("thoughtsTokenCount").orElse(-1);
                if (thoughts >= 0) thinkingTokens = thoughts;
                thoughtsTokens = thoughts;
            }
            if (usage.get("cachedContentTokenCount").isPresent()) {
                cachedTokens = usage.getIntValue("cachedContentTokenCount").orElse(cachedTokens);
            }
        }

        NArrayElement candidates = root.getArray("candidates").orNull();
        if (candidates == null || candidates.isEmpty()) {
            return;
        }
        NObjectElement first = candidates.children().get(0).asObject().orNull();
        if (first == null) return;
        String finish = first.getStringValue("finishReason").orNull();
        if (!NBlankable.isBlank(finish)) {
            stopReason = finish;
        }
        NObjectElement content = first.getObject("content").orNull();
        NArrayElement parts = content == null ? null : content.getArray("parts").orNull();
        if (parts == null) return;
        for (NElement p : parts.children()) {
            NObjectElement part = p.asObject().orNull();
            if (part == null) continue;
            String text = part.getStringValue("text").orNull();
            if (text != null && !text.isEmpty()) {
                deliveredContent = true;
                pipeline.feed(text);
            }
            NObjectElement fn = part.getObject("functionCall").orNull();
            if (fn != null) {
                deliveredContent = true;
                String name = fn.getStringValue("name").orElse("unknown");
                toolCalls.add(new NaruToolCall(UUID.randomUUID().toString(), name, args(fn)));
            }
        }
    }

    private static Map<String, NElement> args(NObjectElement fnCall) {
        return NaruAnthropicResponseParser.parseInput(fnCall.get("args").orNull());
    }

    @Override
    public NaruResponse finish(boolean interrupted) {
        if (thinkingTokens >= 0) {
            pipeline.thinkingTokens(thinkingTokens);
        }
        NaruMessage message = pipeline.finish(interrupted);
        if (!toolCalls.isEmpty()) {
            message = NaruMessage.assistantWithToolCalls(
                            message.getFilteredContent() == null ? "" : message.getFilteredContent(), toolCalls)
                    .setThinkingSegments(message.getThinkingSegments());
        }
        NaruResponse response = new NaruResponse();
        response.setMessage(message);
        response.setStopReason(stopReason);
        response.setDone(!interrupted && ("STOP".equals(stopReason)
                || "MAX_TOKENS".equals(stopReason)
                || "FINISH_REASON_UNSPECIFIED".equals(stopReason)));
        if (usageSeen) {
            int prompt = Math.max(0, promptTokens);
            int candidatesCount = Math.max(0, candidatesTokens);
            int thoughts = Math.max(0, thoughtsTokens);
            int output = candidatesCount + thoughts;
            response.setPromptTokens(prompt);
            response.setEvalTokens(output);
            response.setTotalTokens(totalTokens >= 0 ? totalTokens : prompt + output);
            if (cachedTokens >= 0) {
                response.setCacheReadTokens(cachedTokens);
                response.setCacheWriteTokens(0);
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
