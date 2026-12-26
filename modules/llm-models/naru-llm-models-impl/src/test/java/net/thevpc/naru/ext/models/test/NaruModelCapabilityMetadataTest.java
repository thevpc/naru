package net.thevpc.naru.ext.models.test;

import net.thevpc.naru.api.model.NaruModelCapabilities;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruModelProvider;
import net.thevpc.naru.ext.models.deepseek.NaruDeepSeekProvider;
import net.thevpc.naru.ext.models.gemini.NaruGeminiProvider;
import net.thevpc.naru.ext.models.github.NaruGitHubModelsProvider;
import net.thevpc.naru.ext.models.kimi.NaruKimiProvider;
import net.thevpc.naru.ext.models.openai.NaruOpenAiProvider;
import net.thevpc.naru.ext.models.qwen.NaruQwenProvider;
import net.thevpc.nuts.Nuts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pins the tuned per-family context/capability metadata as provider catalogs evolve. */
public class NaruModelCapabilityMetadataTest {
    @BeforeAll
    static void require() {
        Nuts.require();
    }

    private static NaruModelCapabilities caps(NaruModelProvider p, String model) {
        NaruModelConfig cfg = new NaruModelConfig(p.name(), model);
        return p.getProtocol(cfg, NaruModelContext.standalone()).get().getCapabilities();
    }

    @Test
    public void currentProviderContextWindowsAreTunedPerModelFamily() {
        NaruOpenAiProvider openai = new NaruOpenAiProvider();
        assertEquals(1048576L, caps(openai, "gpt-4.1-mini").contextLength());
        assertEquals(400000L, caps(openai, "gpt-5").contextLength());
        assertEquals(200000L, caps(openai, "o4-mini").contextLength());
        assertEquals(131072L, caps(openai, "gpt-4o").contextLength());

        assertEquals(131072L, caps(new NaruDeepSeekProvider(), "deepseek-chat").contextLength());
        assertTrue(caps(new NaruDeepSeekProvider(), "deepseek-reasoner").isThinking());
        assertEquals(262144L, caps(new NaruKimiProvider(), "kimi-k2-instruct").contextLength());
        assertEquals(131072L, caps(new NaruQwenProvider(), "qwen-plus").contextLength());
        assertEquals(1048576L, caps(new NaruQwenProvider(), "qwen-max-longcontext").contextLength());
        assertEquals(1048576L, caps(new NaruGeminiProvider(), "gemini-2.5-pro").contextLength());
        assertEquals(2097152L, caps(new NaruGeminiProvider(), "gemini-1.5-pro").contextLength());
        assertEquals(16384L, caps(new NaruGitHubModelsProvider(), "microsoft/Phi-4").contextLength());
        assertEquals(1048576L, caps(new NaruGitHubModelsProvider(), "openai/gpt-4.1-mini").contextLength());
    }
}
