package net.thevpc.naru.ext.models.gemini;

import net.thevpc.naru.api.agent.NaruRole;
import net.thevpc.naru.api.model.*;
import net.thevpc.naru.api.registry.NaruToolSchema;
import net.thevpc.nuts.elem.NArrayElementBuilder;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Serializes a {@link NaruModelRequest} into the native Gemini
 * {@code generateContent} wire format.
 *
 * <pre>
 * POST {base}/v1beta/models/{model}:generateContent
 * {
 *   "systemInstruction": {"role": "system", "parts": [{"text": "..."}]},
 *   "contents": [
 *     {"role": "user",      "parts": [{"text": "..."}]},
 *     {"role": "model",     "parts": [{"text": "..."}, {"functionCall": {...}}]},
 *     {"role": "user",      "parts": [{"functionResponse": {...}}]}
 *   ],
 *   "tools": [{"functionDeclarations": [{"name":"...","description":"...","parameters":{...}}]}],
 *   "generationConfig": {"temperature":..., "topP":..., "maxOutputTokens":...,
 *                        "stopSequences":[...]}
 * }
 * </pre>
 *
 * <p>Native Gemini differs from every other protocol NARU speaks in three ways
 * that matter here:
 *
 * <ul>
 *   <li>There is no {@code system} role inside {@code contents}; system material
 *       goes in the separate top-level {@code systemInstruction}.</li>
 *   <li>Assistant is called {@code model}, not {@code assistant}.</li>
 *   <li>Tool definitions are grouped in a single {@code tools[]} entry holding a
 *       list, rather than one entry per tool.</li>
 * </ul>
 *
 * <p>Function calling is still two half-messages rather than one message with
 * both directions: the model's {@code functionCall} parts and the following
 * user's {@code functionResponse} parts are separate {@code contents} entries,
 * which is also how the wire protocol models a tool round trip.
 */
public class NaruGeminiNativeRequestSerializer implements NaruCacheAwareRequestSerializer {

    private static final int DEFAULT_MAX_OUTPUT_TOKENS = 4096;

    @Override
    public NElement serialize(NaruModelRequest request, NaruModelConfig model, NaruModelContext context,
                              NaruCachePlanView plan) {
        NObjectElementBuilder body = NElement.ofObjectBuilder();

        String cachedContent = cachedResourceId(plan, request);
        List<NaruMessage> messages = messagesForRequest(request, plan, cachedContent != null);
        List<NaruToolDefinition> tools = toolsForRequest(request, plan, cachedContent != null);

        List<NElement> systemParts = new ArrayList<>();
        NArrayElementBuilder contents = NElement.ofArrayBuilder();
        appendMessages(messages, systemParts, contents);
        body.set("contents", contents.build());

        if (!systemParts.isEmpty()) {
            body.set("systemInstruction", systemInstruction(systemParts));
        }
        appendTools(tools, body);
        if (cachedContent != null) {
            body.set("cachedContent", cachedContent);
        }

        NObjectElementBuilder genConfig = NElement.ofObjectBuilder();
        boolean hasConfig = false;
        if (model.temperature() != null) {
            genConfig.set("temperature", model.temperature());
            hasConfig = true;
        }
        if (model.nucleusThreshold() != null) {
            genConfig.set("topP", model.nucleusThreshold());
            hasConfig = true;
        }
        if (model.candidateCount() != null && model.candidateCount() > 1) {
            genConfig.set("candidateCount", model.candidateCount());
            hasConfig = true;
        }
        if (model.maxTokens() != null) {
            genConfig.set("maxOutputTokens", model.maxTokens());
            hasConfig = true;
        }
        if (model.stop() != null && !model.stop().isEmpty()) {
            NArrayElementBuilder stopArr = NElement.ofArrayBuilder();
            for (String s : model.stop()) {
                stopArr.add(NElement.ofString(s));
            }
            genConfig.set("stopSequences", stopArr.build());
            hasConfig = true;
        }
        if (Boolean.TRUE.equals(model.logprobs())) {
            genConfig.set("responseLogprobs", true);
            genConfig.set("logprobs", 1);
            hasConfig = true;
        }
        NElement thinkingConfig = thinkingConfig(request);
        if (thinkingConfig != null) {
            genConfig.set("thinkingConfig", thinkingConfig);
            hasConfig = true;
        }
        if (!hasConfig) {
            // Gemini rejects a generationConfig with no recognisable fields
            genConfig.set("maxOutputTokens", DEFAULT_MAX_OUTPUT_TOKENS);
        }
        body.set("generationConfig", genConfig.build());

        return body.build();
    }

    /**
     * Builds the body for {@code POST /v1beta/cachedContents}. It carries the
     * stable prefix (messages, system instruction and tools) that the server will
     * keep behind a resource id; generation options stay on each request.
     */
    public NElement serializeCachedContent(List<NaruContextSegment> prefixSegments,
                                           NaruModelConfig model, String ttl) {
        List<NaruMessage> messages = new ArrayList<>();
        List<NaruToolDefinition> tools = new ArrayList<>();
        if (prefixSegments != null) {
            for (NaruContextSegment segment : prefixSegments) {
                if (segment.content() instanceof NaruSegmentContent.Messages m) {
                    messages.addAll(m.messages());
                } else if (segment.content() instanceof NaruSegmentContent.Tools t) {
                    tools.addAll(t.tools());
                }
            }
        }
        NObjectElementBuilder body = NElement.ofObjectBuilder();
        String modelName = model.model();
        body.set("model", modelName != null && modelName.startsWith("models/")
                ? modelName : "models/" + modelName);
        List<NElement> systemParts = new ArrayList<>();
        NArrayElementBuilder contents = NElement.ofArrayBuilder();
        appendMessages(messages, systemParts, contents);
        body.set("contents", contents.build());
        if (!systemParts.isEmpty()) {
            body.set("systemInstruction", systemInstruction(systemParts));
        }
        appendTools(tools, body);
        if (ttl != null && !ttl.isBlank()) {
            body.set("ttl", ttl);
        }
        return body.build();
    }

    private static String cachedResourceId(NaruCachePlanView plan, NaruModelRequest request) {
        if (plan == null || plan.mode() != NaruCachingMode.EXPLICIT_RESOURCE
                || request == null || request.cacheableContext() == null) {
            return null;
        }
        String id = plan.cachedResourceId();
        return id == null || id.isBlank() || plan.cachedPrefixSegmentCount() <= 0 ? null : id;
    }

    private static List<NaruMessage> messagesForRequest(NaruModelRequest request, NaruCachePlanView plan,
                                                        boolean useResource) {
        if (useResource) {
            List<NaruMessage> out = new ArrayList<>();
            List<NaruContextSegment> segments = request.cacheableContext().segments();
            int from = Math.min(plan.cachedPrefixSegmentCount(), segments.size());
            for (int i = from; i < segments.size(); i++) {
                if (segments.get(i).content() instanceof NaruSegmentContent.Messages m) {
                    out.addAll(m.messages());
                }
            }
            return out;
        }
        return request.messages() == null ? List.of() : request.messages();
    }

    private static List<NaruToolDefinition> toolsForRequest(NaruModelRequest request, NaruCachePlanView plan,
                                                            boolean useResource) {
        if (useResource) {
            List<NaruToolDefinition> out = new ArrayList<>();
            List<NaruContextSegment> segments = request.cacheableContext().segments();
            int from = Math.min(plan.cachedPrefixSegmentCount(), segments.size());
            for (int i = from; i < segments.size(); i++) {
                if (segments.get(i).content() instanceof NaruSegmentContent.Tools t) {
                    out.addAll(t.tools());
                }
            }
            return out;
        }
        return request.tools() == null ? List.of() : request.tools();
    }

    private static void appendMessages(List<NaruMessage> messages, List<NElement> systemParts,
                                       NArrayElementBuilder contents) {
        if (messages == null) {
            return;
        }
        for (NaruMessage m : messages) {
            if (m.getRole() == NaruRole.system) {
                addTextPart(systemParts, m.getFilteredContent());
                continue;
            }
            if (m.getRole() == NaruRole.tool) {
                contents.add(functionResponse(m));
                continue;
            }
            String role = m.getRole() == NaruRole.assistant ? "model" : "user";
            NObjectElementBuilder content = NElement.ofObjectBuilder();
            content.set("role", role);
            List<NElement> parts = new ArrayList<>();
            if (m.getContent() != null && !m.getFilteredContent().isEmpty()) {
                addTextPart(parts, m.getFilteredContent());
            }
            if (m.getImages() != null) {
                for (String img : m.getImages()) {
                    NObjectElementBuilder inline = NElement.ofObjectBuilder();
                    inline.set("inline_data", inlineData(img).build());
                    parts.add(inline.build());
                }
            }
            if (m.getToolCalls() != null) {
                for (NaruToolCall tc : m.getToolCalls()) {
                    NObjectElementBuilder call = NElement.ofObjectBuilder();
                    call.set("name", tc.getName());
                    call.set("args", NElement.of(tc.getArguments() != null
                            ? tc.getArguments() : new LinkedHashMap<>()));
                    NObjectElementBuilder fn = NElement.ofObjectBuilder();
                    fn.set("functionCall", call.build());
                    parts.add(fn.build());
                }
            }
            if (parts.isEmpty()) {
                // Gemini rejects a contents entry with no parts, and an empty
                // assistant turn happens when a model call produced nothing
                // usable. Send a single space rather than an invalid request.
                addTextPart(parts, " ");
            }
            NArrayElementBuilder partArr = NElement.ofArrayBuilder();
            for (NElement p : parts) {
                partArr.add(p);
            }
            content.set("parts", partArr.build());
            contents.add(content.build());
        }
    }

    private static NElement systemInstruction(List<NElement> systemParts) {
        NObjectElementBuilder instruction = NElement.ofObjectBuilder();
        instruction.set("role", "system");
        NArrayElementBuilder arr = NElement.ofArrayBuilder();
        for (NElement p : systemParts) {
            arr.add(p);
        }
        instruction.set("parts", arr.build());
        return instruction.build();
    }

    private static void appendTools(List<NaruToolDefinition> tools, NObjectElementBuilder body) {
        if (tools == null || tools.isEmpty()) {
            return;
        }
        NArrayElementBuilder declarations = NElement.ofArrayBuilder();
        for (NaruToolDefinition t : tools) {
            if (t instanceof NaruToolDefinitionFunction) {
                declarations.add(declaration((NaruToolDefinitionFunction) t));
            }
        }
        NObjectElementBuilder toolObj = NElement.ofObjectBuilder();
        toolObj.set("functionDeclarations", declarations.build());
        NArrayElementBuilder toolArr = NElement.ofArrayBuilder();
        toolArr.add(toolObj.build());
        body.set("tools", toolArr.build());
    }

    /**
     * Native Gemini thinking control. Gemini 2.5 takes
     * {@code thinkingBudget} ({@code 0} off, {@code -1} dynamic); Gemini 3 and
     * later take {@code thinkingLevel}. The resolved capability kind decides,
     * not the model name, because a registration may declare either.
     */
    private static NElement thinkingConfig(NaruModelRequest request) {
        NaruThinkingResolution resolution = request.thinkingResolution();
        if (resolution == null || resolution.hasError()) {
            return null;
        }
        NaruThinkingRequest r = resolution.request();
        if (r.thinkingType() == NaruThinkingRequest.ThinkingType.DISABLED) {
            return null;
        }
        NObjectElementBuilder cfg = NElement.ofObjectBuilder();
        boolean includeThoughts = true;
        switch (r.depthType()) {
            case LEVEL:
                cfg.set("thinkingLevel", r.level());
                includeThoughts = !"off".equalsIgnoreCase(r.level())
                        && !"none".equalsIgnoreCase(r.level());
                break;
            case BUDGET:
                cfg.set("thinkingBudget", r.budget());
                includeThoughts = r.budget() != 0;
                break;
            case NONE_SENT:
            default:
                if (r.thinkingType() == NaruThinkingRequest.ThinkingType.MODE
                        || r.thinkingType() == NaruThinkingRequest.ThinkingType.ENABLED) {
                    String level = resolution.capability().defaultLevel();
                    if (level != null) {
                        cfg.set("thinkingLevel", level);
                    }
                } else {
                    return null;
                }
                break;
        }
        cfg.set("includeThoughts", includeThoughts);
        return cfg.build();
    }

    private static void addTextPart(List<NElement> into, String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        NObjectElementBuilder part = NElement.ofObjectBuilder();
        part.set("text", text);
        into.add(part.build());
    }

    private static NObjectElementBuilder inlineData(String base64) {
        NObjectElementBuilder data = NElement.ofObjectBuilder();
        data.set("mime_type", NaruImageSupport.mimeType(base64));
        data.set("data", NaruImageSupport.rawBase64(base64));
        return data;
    }

    /**
     * A tool result is a {@code functionResponse} part on a {@code user} turn.
     * Gemini matches it to the call by name, not by id, so the tool name is what
     * has to survive the translation.
     */
    private static NElement functionResponse(NaruMessage m) {
        NObjectElementBuilder response = NElement.ofObjectBuilder();
        response.set("name", m.getToolName() != null ? m.getToolName() : "tool");
        NObjectElementBuilder wrapper = NElement.ofObjectBuilder();
        wrapper.set("result", m.getFilteredContent() != null ? m.getFilteredContent() : "");
        response.set("response", wrapper.build());

        NObjectElementBuilder part = NElement.ofObjectBuilder();
        part.set("functionResponse", response.build());

        NObjectElementBuilder content = NElement.ofObjectBuilder();
        content.set("role", "user");
        NArrayElementBuilder partArr = NElement.ofArrayBuilder();
        partArr.add(part.build());
        content.set("parts", partArr.build());
        return content.build();
    }

    private static NElement declaration(NaruToolDefinitionFunction fct) {
        NObjectElementBuilder d = NElement.ofObjectBuilder();
        d.set("name", fct.getName());
        d.set("description", fct.getDescription() != null ? fct.getDescription() : "");
        d.set("parameters", NaruToolSchema.functionSchema(fct.getParams()));
        return d.build();
    }
}
