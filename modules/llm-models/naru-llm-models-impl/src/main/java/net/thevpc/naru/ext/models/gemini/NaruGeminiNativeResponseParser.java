package net.thevpc.naru.ext.models.gemini;

import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.model.NaruResponse;
import net.thevpc.naru.api.model.NaruToolCall;
import net.thevpc.naru.ext.models.anthropic.NaruAnthropicResponseParser;
import net.thevpc.nuts.elem.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Parses a native Gemini {@code generateContent} response.
 *
 * <pre>
 * {
 *   "candidates": [{
 *     "content": {"role": "model", "parts": [
 *        {"text": "..."},
 *        {"functionCall": {"name": "search", "args": {"q": "naru"}}}
 *     ]},
 *     "finishReason": "STOP" | "MAX_TOKENS" | "SAFETY"
 *   }],
 *   "usageMetadata": {
 *     "promptTokenCount": 100,
 *     "candidatesTokenCount": 20,
 *     "totalTokenCount": 120,
 *     "cachedContentTokenCount": 80
 *   }
 * }
 * </pre>
 */
public class NaruGeminiNativeResponseParser implements NElementDeserializer<NaruResponse> {

    @Override
    public NaruResponse toObject(NElementDeserializerContext context) {
        NaruResponse response = new NaruResponse();
        NObjectElement root = context.element().asObject().orNull();
        if (root == null) {
            return response;
        }

        NObjectElement usage = root.getObject("usageMetadata").orNull();
        if (usage != null) {
            int promptTokens = usage.getIntValue("promptTokenCount").orElse(0);
            int candidates = usage.getIntValue("candidatesTokenCount").orElse(0);
            // Gemini reports reasoning ("thoughts") outside candidatesTokenCount
            // but bills it as output, so normalize evalTokens to include it.
            int thoughts = usage.getIntValue("thoughtsTokenCount").orElse(-1);
            if (thoughts >= 0) {
                response.setThinkingTokens(thoughts);
            }
            int outputTokens = candidates + Math.max(0, thoughts);
            response.setPromptTokens(promptTokens);
            response.setEvalTokens(outputTokens);
            response.setTotalTokens(usage.getIntValue("totalTokenCount")
                    .orElse(promptTokens + outputTokens));

            // As with every other provider, cached tokens are a breakdown of the
            // prompt total rather than an addition to it, and Gemini has no
            // cache-write class (see the OpenAI parser for why 0, not the
            // uncached remainder).
            int cached = usage.getIntValue("cachedContentTokenCount").orElse(-1);
            if (cached >= 0) {
                response.setCacheReadTokens(cached);
                response.setCacheWriteTokens(0);
            }
        }

        NArrayElement candidates = root.getArray("candidates").orNull();
        if (candidates != null) {
            NObjectElement first = candidates.children().isEmpty() ? null
                    : candidates.children().get(0).asObject().orNull();
            if (first != null) {
                String finish = first.getStringValue("finishReason").orElse("");
                response.setStopReason(finish);
                response.setDone("STOP".equals(finish)
                        || "MAX_TOKENS".equals(finish)
                        || "FINISH_REASON_UNSPECIFIED".equals(finish));

                StringBuilder text = new StringBuilder();
                List<NaruToolCall> calls = new ArrayList<>();
                NObjectElement content = first.getObject("content").orNull();
                NArrayElement parts = content == null ? null : content.getArray("parts").orNull();
                if (parts != null) {
                    for (NElement p : parts.children()) {
                        NObjectElement part = p.asObject().orNull();
                        if (part == null) {
                            continue;
                        }
                        String t = part.getStringValue("text").orNull();
                        if (t != null) {
                            if (text.length() > 0 && !t.isEmpty()) {
                                text.append("\n");
                            }
                            text.append(t);
                        }
                        NObjectElement fnCall = part.getObject("functionCall").orNull();
                        if (fnCall != null) {
                            String name = fnCall.getStringValue("name").orElse("unknown");
                            calls.add(new NaruToolCall(UUID.randomUUID().toString(), name, args(fnCall)));
                        }
                    }
                }
                NObjectElement logprobsResult = first.getObject("logprobsResult").orNull();
                if (logprobsResult != null) {
                    java.util.List<Double> lps = new java.util.ArrayList<>();
                    NArrayElement chosen = logprobsResult.getArray("chosenCandidates").orNull();
                    if (chosen != null) {
                        for (NElement c : chosen.children()) {
                            NObjectElement co = c.asObject().orNull();
                            if (co == null) {
                                continue;
                            }
                            Number lp = co.get("logProbability").flatMap(x -> x.asNumberValue()).orNull();
                            if (lp != null) {
                                lps.add(lp.doubleValue());
                            }
                        }
                    }
                    if (lps.isEmpty()) {
                        NArrayElement top = logprobsResult.getArray("topCandidates").orNull();
                        if (top != null) {
                            for (NElement step : top.children()) {
                                NObjectElement so = step.asObject().orNull();
                                NArrayElement cands = so == null ? null : so.getArray("candidates").orNull();
                                if (cands == null || cands.children().isEmpty()) {
                                    continue;
                                }
                                NObjectElement firstCand = cands.children().get(0).asObject().orNull();
                                Number lp = firstCand == null ? null
                                        : firstCand.get("logProbability").flatMap(x -> x.asNumberValue()).orNull();
                                if (lp != null) {
                                    lps.add(lp.doubleValue());
                                }
                            }
                        }
                    }
                    response.setLogprobs(lps);
                }
                if (calls.isEmpty()) {
                    response.setMessage(NaruMessage.assistant(text.toString()));
                } else {
                    response.setMessage(NaruMessage.assistantWithToolCalls(text.toString(), calls));
                }
            }
        }
        return response;
    }

    /**
     * Reuses the shared argument conversion rather than reimplementing it, so
     * Gemini and Anthropic cannot drift apart on how a tool's arguments become
     * Java values.
     */
    private static Map<String, NElement> args(NObjectElement fnCall) {
        return NaruAnthropicResponseParser.parseInput(fnCall.get("args").orNull());
    }
}
