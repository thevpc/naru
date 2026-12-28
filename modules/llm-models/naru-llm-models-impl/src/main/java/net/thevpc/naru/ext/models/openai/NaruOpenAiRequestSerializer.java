package net.thevpc.naru.ext.models.openai;

import net.thevpc.naru.api.agent.NaruRole;
import net.thevpc.naru.api.model.*;
import net.thevpc.naru.api.registry.NaruToolParameter;
import net.thevpc.naru.api.registry.NaruToolSchema;
import net.thevpc.naru.ext.models.thinking.NaruOpenAiThinkingWire;
import net.thevpc.naru.ext.models.thinking.NaruThinkingWire;
import net.thevpc.nuts.elem.NArrayElementBuilder;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementWriter;
import net.thevpc.nuts.elem.NObjectElementBuilder;

import java.util.*;

public class NaruOpenAiRequestSerializer implements NaruModelRequestSerializer {

    private final NaruThinkingWire thinkingWire;
    private final boolean includeReasoningContent;

    public NaruOpenAiRequestSerializer() {
        this(NaruOpenAiThinkingWire.INSTANCE, false);
    }

    public NaruOpenAiRequestSerializer(NaruThinkingWire thinkingWire) {
        this(thinkingWire, false);
    }

    public NaruOpenAiRequestSerializer(NaruThinkingWire thinkingWire, boolean includeReasoningContent) {
        this.thinkingWire = thinkingWire == null ? NaruThinkingWire.NONE : thinkingWire;
        this.includeReasoningContent = includeReasoningContent;
    }

    @Override
    public NElement serialize(NaruModelRequest request, NaruModelConfig model, NaruModelContext context) {
        return serialize(request, model, context, false);
    }

    @Override
    public NElement serialize(NaruModelRequest request, NaruModelConfig model, NaruModelContext context, boolean stream) {
        NObjectElementBuilder body = NElement.ofObjectBuilder();

        body.set("model", model.model());
        // Set explicitly rather than left to default: the whole point of the
        // streaming call is that the server sends frames, and a body that merely
        // omits the flag gets a single buffered document back.
        body.set("stream", stream);
        if (stream) {
            // Without this most OpenAI-compatible servers omit usage from the
            // stream, and a streamed turn would then be metered as free while
            // the identical batched turn is charged. That asymmetry is a billing
            // bug, not a missing field.
            body.set("stream_options",
                    NElement.ofObjectBuilder()
                            .set("include_usage", true)
                            .build());
        }

        // Process Messages
        NArrayElementBuilder msgList = NElement.ofArrayBuilder();
        if (request.messages() != null) {
            for (NaruMessage m : request.messages()) {
                msgList.add(messageToElement(m));
            }
        }
        body.set("messages", msgList.build());

        // Process Tools (OpenAI wrapped schema format)
        List<NaruToolDefinition> tools = request.tools();
        if (tools != null && !tools.isEmpty()) {
            NArrayElementBuilder toolList = NElement.ofArrayBuilder();
            for (NaruToolDefinition t : tools) {
                if (t instanceof NaruToolDefinitionFunction) {
                    toolList.add(toOpenAiToolDefinition((NaruToolDefinitionFunction) t));
                }
            }
            body.set("tools", toolList.build());
        }

        // Standard OpenAI Hyper-parameters belong right at the root, NOT inside an options block
        if (model.temperature() != null) body.set("temperature", model.temperature());
        if (model.nucleusThreshold() != null) body.set("top_p", model.nucleusThreshold());
        if (model.maxTokens() != null) body.set("max_tokens", model.maxTokens());
        if (model.stop() != null && !model.stop().isEmpty()) {
            NArrayElementBuilder stopArr = NElement.ofArrayBuilder();
            for (String s : model.stop()) {
                stopArr.add(NElement.ofString(s));
            }
            body.set("stop", stopArr.build());
        }
        if (Boolean.TRUE.equals(model.logprobs())) {
            body.set("logprobs", true);
            body.set("top_logprobs", 1);
        }

        // The provider preset owns the dialect; the serializer only asks it once.
        thinkingWire.apply(body, request.thinkingResolution(), model, context);

        return body.build();
    }

    private NElement toOpenAiToolDefinition(NaruToolDefinitionFunction fct) {
        NObjectElementBuilder functionBlock = NElement.ofObjectBuilder();
        functionBlock.set("name", fct.getName());
        functionBlock.set("description", fct.getDescription() != null ? fct.getDescription() : "");
        functionBlock.set("parameters", NaruToolSchema.functionSchema(fct.getParams()));

        return NElement.ofObjectBuilder()
                .set("type", "function")
                .set("function", functionBlock.build())
                .build();
    }

    /**
     * @deprecated use {@link NaruToolSchema#paramToSchema(NaruToolParameter)}. Kept
     * because this is a published entry point; it delegates so that every protocol
     * shares one writer instead of each keeping a copy of it.
     */
    @Deprecated
    public static NElement paramToSchema(NaruToolParameter p) {
        return NaruToolSchema.paramToSchema(p);
    }

    private NElement messageToElement(NaruMessage m) {
        NObjectElementBuilder msgObj = NElement.ofObjectBuilder();
        msgObj.set("role", m.getRole().id());
        msgObj.set("content", m.getFilteredContent() != null ? m.getFilteredContent() : "");
        if (includeReasoningContent && m.getRole() == NaruRole.assistant
                && m.getThinking() != null && !m.getThinking().isEmpty()) {
            // DeepSeek and Kimi require the previous assistant turns'
            // reasoning_content to be replayed when the request carries tools;
            // dropping it is an HTTP 400, not a lossy optimization.
            msgObj.set("reasoning_content", m.getThinking());
        }

        // 1. Tool Message Execution Outputs
        if (m.getRole() == NaruRole.tool) {
            msgObj.set("tool_call_id", m.getToolCallId() != null ? m.getToolCallId() : "call_" + m.getToolName());
            if (m.getToolName() != null) {
                msgObj.set("name", m.getToolName());
            }
            return msgObj.build();
        }

        // 2. Assistant Message Containing Tool Invocations
        if (m.getRole() == NaruRole.assistant && m.hasToolCalls()) {
            NArrayElementBuilder callsArr = NElement.ofArrayBuilder();
            for (NaruToolCall tc : m.getToolCalls()) {
                NObjectElementBuilder call = NElement.ofObjectBuilder();
                String callId = tc.getId() != null ? tc.getId() : "call_" + tc.getName();

                call.set("id", callId);
                call.set("type", "function");

                NObjectElementBuilder fn = NElement.ofObjectBuilder();
                fn.set("name", tc.getName());

                if (tc.getArguments() != null) {
                    // FIXED: OpenAI strictly mandates that arguments are passed as a JSON-escaped string
                    String jsonStringArgs = NElementWriter.ofJson().formatPlain(NElement.of(tc.getArguments()));
                    fn.set("arguments", NElement.ofString(jsonStringArgs));
                } else {
                    fn.set("arguments", NElement.ofString("{}"));
                }

                call.set("function", fn.build());
                callsArr.add(call.build());
            }
            msgObj.set("tool_calls", callsArr.build());
            return msgObj.build();
        }

        // 3. Multimodal Content (User / System with Images)
        if (m.getImages() != null && !m.getImages().isEmpty()) {
            NArrayElementBuilder contentParts = NElement.ofArrayBuilder();

            NObjectElementBuilder textPart = NElement.ofObjectBuilder();
            textPart.set("type", "text");
            textPart.set("text", m.getFilteredContent() != null ? m.getFilteredContent() : "");
            contentParts.add(textPart.build());

            for (String img : m.getImages()) {
                NObjectElementBuilder imgPart = NElement.ofObjectBuilder();
                imgPart.set("type", "image_url");

                NObjectElementBuilder imgUrl = NElement.ofObjectBuilder();
                imgUrl.set("url", "data:" + NaruImageSupport.mimeType(img) + ";base64,"
                        + NaruImageSupport.rawBase64(img));
                imgPart.set("image_url", imgUrl.build());
                contentParts.add(imgPart.build());
            }
            msgObj.set("content", contentParts.build());
        }

        return msgObj.build();
    }
}
