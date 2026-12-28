package net.thevpc.naru.ext.models.ollama;

import net.thevpc.naru.api.agent.NaruRole;
import net.thevpc.naru.api.model.*;
import net.thevpc.naru.ext.models.NaruModelProtocolBase;
import net.thevpc.naru.api.registry.NaruToolSchema;
import net.thevpc.nuts.elem.*;
import net.thevpc.nuts.util.NLiteral;

import java.util.*;

public class NaruOllamaNativeRequestSerializer implements NaruModelRequestSerializer {
    /** Window requested when the model config sets none; {@code -Dnaru.ollama.defaultNumCtx} overrides it. */
    static final long DEFAULT_NUM_CTX = Long.getLong("naru.ollama.defaultNumCtx", 32768L);


    @Override
    public NElement serialize(NaruModelRequest request, NaruModelConfig model, NaruModelContext context) {
        return serialize(request, model, context, false);
    }

    @Override
    public NElement serialize(NaruModelRequest request, NaruModelConfig model, NaruModelContext context, boolean stream) {
        NObjectElementBuilder body = NElement.ofObjectBuilder();

        body.set("model", model.model());
        // Must be explicit: with stream:false Ollama buffers the entire
        // generation and returns one JSON document, so asking for a stream and
        // omitting the flag looks like a model with nothing to say.
        body.set("stream", stream);

        // Ollama returns no message.thinking unless the request asks for it, and
        // rejects a model that cannot think if the request insists. Both the decision
        // and its absence are deliberate: the protocol resolves it from the model's
        // declared capability, and leaving it out entirely would mean never
        // reasoning at all. See NaruModelProtocolOllamaNative#THINK_ENV.
        if (request.env() != null) {
            NElement think = request.env().get(NaruModelProtocolOllamaNative.THINK_ENV);
            if (think != null && think.isBoolean()) {
                body.set("think", think.asBooleanValue().orElse(false));
            } else if (think != null && think.isAnyString()) {
                // gpt-oss-style models accept a level name from /api/show; sending
                // an unsupported one is the model's fallback, not a 400. The marker
                // says the name came from the model; without it only the common
                // vocabulary is trusted, so a typo is omitted rather than sent.
                String level = think.asStringValue().orNull();
                NElement marked = request.env().get(NaruModelProtocolOllamaNative.THINK_LEVEL_ENV);
                boolean declaredLevel = marked != null && marked.isBoolean()
                        && Boolean.TRUE.equals(marked.asBooleanValue().orNull());
                if (level != null && (declaredLevel || isCommonLevel(level))) {
                    body.set("think", level);
                }
            }
        }

        // 1. Process Messages (Native Flat-Multimodal and Tool Context formatting)
        NArrayElementBuilder msgList = NElement.ofArrayBuilder();
        if (request.messages() != null) {
            for (NaruMessage m : request.messages()) {
                msgList.add(messageToElement(m));
            }
        }
        body.set("messages", msgList.build());
        List<NaruToolDefinition> tools = request.tools();
        if (tools != null && !tools.isEmpty()) {
            NArrayElementBuilder toolList = NElement.ofArrayBuilder();
            for (NaruToolDefinition t : tools) {
                if (t instanceof NaruToolDefinitionFunction) {
                    toolList.add(toNativeToolDefinition((NaruToolDefinitionFunction) t));
                }
            }
            body.set("tools", toolList.build());
        }

        // Ollama keeps a model resident for five minutes by default, which makes a
        // large local model reload from disk between turns. A session that knows it
        // will keep coding can ask for a longer (or infinite) lease.
        String keepAlive = stringConfig(context, "ollama.keepAlive");
        if (keepAlive != null) {
            // Ollama takes either a duration ("30m") or a number of seconds; send a
            // bare number as a number so "-1" is not mistaken for a malformed duration.
            Long seconds = NLiteral.of(keepAlive).asLong().orNull();
            if (seconds != null) {
                body.set("keep_alive", seconds);
            } else {
                body.set("keep_alive", keepAlive);
            }
        }

        if (Boolean.TRUE.equals(model.logprobs())) {
            body.set("logprobs", true);
            body.set("top_logprobs", 1);
        }

        // 3. Process Configuration Parameters (Nested inside an options block)
        NElement options = buildNativeOptions(model, context);
        if (options != null && !options.isEmpty()) {
            body.set("options", options);
        }

        return body.build();
    }

    private static boolean isCommonLevel(String value) {
        switch (value.toLowerCase(java.util.Locale.ROOT)) {
            case "none":
            case "off":
            case "minimal":
            case "low":
            case "medium":
            case "high":
            case "xhigh":
            case "max":
                return true;
            default:
                return false;
        }
    }

    private NElement toNativeToolDefinition(NaruToolDefinitionFunction fct) {
        // Ollama's native /api/chat requires each tools[] entry to be wrapped as
        // {"type":"function","function":{...}}. Emitting the function object bare
        // makes ollama silently drop the tool (the model then sees an empty tools
        // list and can emit malformed tool calls with an empty name).
        //
        // The parameters block is written by the shared writer for the same reason:
        // an inline copy of it used to emit only type+description per parameter,
        // which stripped every nested shape. plan_create reached ollama with
        // items:{"type":"array"} and no element schema, so the model had no way to
        // learn what a plan item is.
        NObjectElementBuilder functionBlock = NElement.ofObjectBuilder();
        functionBlock.set("name", fct.getName());
        functionBlock.set("description", fct.getDescription() != null ? fct.getDescription() : "");
        functionBlock.set("parameters", NaruToolSchema.functionSchema(fct.getParams()));

        return NElement.ofObjectBuilder()
                .set("type", "function")
                .set("function", functionBlock.build())
                .build();
    }

    private NElement buildNativeOptions(NaruModelConfig model, NaruModelContext context) {
        NObjectElementBuilder options = NElement.ofObjectBuilder();
        // Ollama truncates the prompt to its own default window (4096 tokens) when num_ctx is
        // absent, and it drops the START of the prompt: the system prompt and the task. An
        // agent prompt alone is about that size, so always ask for a usable window.
        //
        // Precedence: the registration's contextLength, then the task/session setting
        // ollama.numCtx, then the JVM-wide default. A 128 GB workstation can afford a much
        // larger window than a laptop, and the per-task setting is how a session says so
        // without rewriting the registration every time.
        Long numCtx = model.contextLength();
        if (numCtx == null) {
            numCtx = longConfig(context, "ollama.numCtx");
        }
        options.set("num_ctx", numCtx != null ? numCtx : DEFAULT_NUM_CTX);
        if (model.temperature() != null) options.set("temperature", model.temperature());
        if (model.nucleusThreshold() != null) options.set("top_p", model.nucleusThreshold());
        if (model.candidateCount() != null) options.set("top_k", model.candidateCount());
        if (model.maxTokens() != null) options.set("num_predict", model.maxTokens());
        if (model.stop() != null && !model.stop().isEmpty()) {
            NArrayElementBuilder stopArr = NElement.ofArrayBuilder();
            for (String s : model.stop()) {
                stopArr.add(NElement.ofString(s));
            }
            options.set("stop", stopArr.build());
        }
        return options.build();
    }

    private static Long longConfig(NaruModelContext context, String key) {
        if (context == null) {
            return null;
        }
        try {
            NElement value = context.config(key).orNull();
            return value == null ? null : NLiteral.of(value).asLong().orNull();
        } catch (RuntimeException e) {
            // a malformed setting must not break every request; fall back to the default
            return null;
        }
    }

    private static String stringConfig(NaruModelContext context, String key) {
        if (context == null) {
            return null;
        }
        try {
            NElement value = context.config(key).orNull();
            return value == null ? null : NLiteral.of(value).asString().orNull();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private NElement messageToElement(NaruMessage m) {
        NObjectElementBuilder msgObj = NElement.ofObjectBuilder();
        msgObj.set("role", m.getRole().id());
        msgObj.set("content", m.getFilteredContent() != null ? m.getFilteredContent() : ""); // default for all

        // 1. Tool Message Execution Outputs (Native spec tracking)
        if (m.getRole() == NaruRole.tool) {
            return msgObj.build();
        }

        // 2. Assistant Message Containing Tool Invocations
        if (m.getRole() == NaruRole.assistant && m.hasToolCalls()) {
            msgObj.set("content", "");
            NArrayElementBuilder callsArr = NElement.ofArrayBuilder();
            for (NaruToolCall tc : m.getToolCalls()) {
                NObjectElementBuilder call = NElement.ofObjectBuilder();
                NObjectElementBuilder fn = NElement.ofObjectBuilder();

                fn.set("name", tc.getName());

                if (tc.getArguments() != null) {
                    // Ollama native accepts "arguments" as a first-class object (both
                    // in the model response and in history). Serializing it as an
                    // embedded JSON string forced escaping of nested quotes/newlines
                    // that the Nuts HTTP writer does not emit correctly — ollama
                    // rejected the request with "can't find closing '}' symbol".
                    fn.set("arguments", NElement.of(tc.getArguments()));
                }

                call.set("id", "call_"+tc.getName());
                call.set("type", "function");
                call.set("function", fn.build());
                callsArr.add(call.build());
            }
            msgObj.set("tool_calls", callsArr.build());
            return msgObj.build();
        }

        // 3. Multimodal Content (User / System with Images)
        if (m.getImages() != null && !m.getImages().isEmpty()) {
            NArrayElementBuilder imagesArr = NElement.ofArrayBuilder();
            for (String img : m.getImages()) {
                // Native Ollama expects raw base64 data strings without data-URI schema prefixes
                imagesArr.add(NElement.ofString(NaruImageSupport.rawBase64(img)));
            }
            // Images sit as a flat array on the message root level, alongside plain text "content"
            msgObj.set("images", imagesArr.build());
        }

        return msgObj.build();
    }
}
