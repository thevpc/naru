package net.thevpc.naru.api.model;

import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementWriter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NaruThinkingPresetsTest {

    private String oldUserDir;

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    @AfterEach
    void restore() {
        if (oldUserDir != null) {
            System.setProperty("user.dir", oldUserDir);
        }
    }

    private static NaruThinkingPresets.Match match(String provider, String model) {
        return NaruThinkingPresets.forModel(provider, model);
    }

    @Test
    void deepSeekHasToggleAndDepthAxes() {
        NaruThinkingPresets.Match m = match("deepseek", "deepseek-v4-pro");
        assertNotNull(m);
        assertEquals(NaruThinkingCapability.ThinkingKind.TOGGLE, m.capability().thinkingKind());
        assertEquals(NaruThinkingCapability.DepthKind.LADDER, m.capability().depthKind());
        assertTrue(m.capability().canDisable());
        assertTrue(m.capability().thinksByDefault());
        assertEquals("high", m.capability().defaultLevel());
        assertEquals("deepseek", m.wire());
    }

    @Test
    void grok47IsAlwaysAndCannotDisable() {
        NaruThinkingPresets.Match m = match("xai", "grok-4.7");
        assertEquals(NaruThinkingCapability.Reasoning.ALWAYS, m.capability().reasoning());
        assertFalse(m.capability().canDisable());
        assertEquals(NaruThinkingCapability.DepthKind.LADDER, m.capability().depthKind());
    }

    @Test
    void mistralLargeAlwaysReasonsAndSmallFusesToggleAndNone() {
        NaruThinkingPresets.Match large = match("mistral", "mistral-large-4-0");
        assertEquals(NaruThinkingCapability.Reasoning.ALWAYS, large.capability().reasoning());
        assertFalse(large.capability().canDisable());

        NaruThinkingPresets.Match small = match("mistral", "mistral-small-2603");
        assertEquals(NaruThinkingCapability.ThinkingKind.TOGGLE, small.capability().thinkingKind());
        assertTrue(small.capability().canDisable());
        assertTrue(small.capability().noneIsOff());
    }

    @Test
    void kimiK26TogglesAndK3UsesEffort() {
        NaruThinkingPresets.Match k26 = match("kimi", "kimi-k2.6");
        assertEquals(NaruThinkingCapability.ThinkingKind.TOGGLE, k26.capability().thinkingKind());
        assertTrue(k26.capability().thinksByDefault());
        assertEquals("kimi", k26.wire());

        NaruThinkingPresets.Match k3 = match("kimi", "kimi-k3");
        assertEquals(NaruThinkingCapability.DepthKind.LADDER, k3.capability().depthKind());
        assertEquals(NaruThinkingCapability.Reasoning.ALWAYS, k3.capability().reasoning());
        assertEquals("max", k3.capability().defaultLevel());
    }

    @Test
    void anthropicSonnet55HasModesAndEffort() {
        NaruThinkingPresets.Match m = match("anthropic", "claude-sonnet-5-5");
        assertEquals(NaruThinkingCapability.ThinkingKind.MODES, m.capability().thinkingKind());
        assertEquals(NaruThinkingCapability.DepthKind.LADDER, m.capability().depthKind());
        assertEquals(NaruThinkingCapability.Scope.WHOLE_RESPONSE, m.capability().depthScope());
        assertTrue(m.capability().modes().contains("between_tools"));
        assertEquals("anthropic-between-tools", m.wire());
    }

    @Test
    void githubIsRetiredAndUnknownModelsFallBackToNoControl() {
        assertEquals(NaruThinkingCapability.Reasoning.NEVER, match("github", "openai/gpt-4o").capability().reasoning());
        assertNull(match("openai", "not-a-real-model"));
    }

    @Test
    void userOverrideIsMergedAfterBuiltIns() throws Exception {
        oldUserDir = System.getProperty("user.dir");
        Path dir = Files.createTempDirectory("naru-presets-v2");
        System.setProperty("user.dir", dir.toString());
        Path config = dir.resolve(".naru/config/thinking-presets.tson");
        Files.createDirectories(config.getParent());
        NElement preset = NElement.ofObjectBuilder()
                .set("provider", "openai")
                .set("model", "my-private-model*")
                .set("capability", "none;depth=ladder:low,high:high")
                .set("wire", "openai")
                .build();
        NElement root = NElement.ofObjectBuilder()
                .set("presets", NElement.ofArray(preset))
                .build();
        Files.writeString(config, NElementWriter.ofTson().formatPlain(root));
        NaruThinkingPresets.reloadUserPresetsForTests();

        NaruThinkingPresets.Match m = match("openai", "my-private-model-1");
        assertNotNull(m);
        assertEquals("high", m.capability().defaultLevel());
        assertEquals("openai", m.wire());
    }
}
