package net.thevpc.naru.ext.models.thinking;

import java.util.Locale;

/** Data-preset wire ids to the adapter that implements them. */
public final class NaruThinkingWireRegistry {

    private NaruThinkingWireRegistry() {
    }

    public static NaruThinkingWire of(String id) {
        if (id == null || id.isBlank()) {
            return NaruOpenAiThinkingWire.INSTANCE;
        }
        switch (id.toLowerCase(Locale.ROOT)) {
            case "openai":
            case "openai-effort":
                return NaruOpenAiThinkingWire.INSTANCE;
            case "openrouter":
                return NaruOpenRouterThinkingWire.INSTANCE;
            case "qwen":
                return NaruQwenThinkingWire.INSTANCE;
            case "deepseek":
                return NaruDeepSeekThinkingWire.INSTANCE;
            case "xai":
                return NaruXaiThinkingWire.INSTANCE;
            case "kimi":
                return NaruKimiThinkingWire.INSTANCE;
            case "chat-template-thinking":
                return NaruChatTemplateThinkingWire.INSTANCE;
            case "chat-template-enable-thinking":
                return NaruChatTemplateEnableThinkingWire.INSTANCE;
            case "chat-template-reasoning-effort":
                return NaruChatTemplateReasoningEffortWire.INSTANCE;
            case "none":
                return NaruThinkingWire.NONE;
            default:
                // An unknown adapter id is not guessed at: send nothing.
                return NaruThinkingWire.NONE;
        }
    }
}
