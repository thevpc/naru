package net.thevpc.naru.ext.models.openai;

import net.thevpc.naru.ext.models.deepseek.NaruDeepSeekProvider;
import net.thevpc.naru.ext.models.kimi.NaruKimiProvider;
import net.thevpc.naru.ext.models.nvidia.NaruNvidiaProvider;
import net.thevpc.naru.ext.models.openrouter.NaruOpenRouterProvider;
import net.thevpc.nuts.Nuts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Captured policy matrix for assistant reasoning_content replay (T11). */
class NaruOpenAiReplayPolicyTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    @Test
    void replayOnlyWhereProviderRequiresIt() {
        assertTrue(new NaruDeepSeekProvider().requiresReasoningContent("deepseek-v4-pro"));
        assertTrue(new NaruKimiProvider().requiresReasoningContent("kimi-k2.6"));
        assertTrue(new NaruKimiProvider().requiresReasoningContent("kimi-k3"));
        assertTrue(new NaruNvidiaProvider().requiresReasoningContent("deepseek-ai/deepseek-v4-pro"),
                "NVIDIA's hosted DeepSeek rows follow the DeepSeek replay rule");
        assertFalse(new NaruNvidiaProvider().requiresReasoningContent("moonshotai/kimi-k3.1-pro"),
                "the NVIDIA Kimi row uses its own wire and has no verified replay requirement");
        assertFalse(new NaruNvidiaProvider().requiresReasoningContent("qwen/qwen4-35b-a3b"));
        assertFalse(new NaruOpenRouterProvider().requiresReasoningContent("deepseek/deepseek-v4-pro"),
                "OpenRouter live 2026-12-25 accepted a tool loop without replaying reasoning_content");
        assertFalse(new NaruOpenAiProvider().requiresReasoningContent("gpt-5"));
    }
}
