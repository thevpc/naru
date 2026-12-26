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
        NaruThinkingPresets.reloadUserPresetsForTests();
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
        assertEquals("2026-12-06", m.asOf(), "built-in rows carry their verification date");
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
    void liveVerifiedAdditiveRowsCoverGemini38AndMistralDottedAlias() {
        NaruThinkingPresets.Match g38 = match("gemini", "gemini-3.8-flash");
        assertNotNull(g38);
        assertEquals(java.util.List.of("low", "medium", "high"), g38.capability().levels(),
                "live 2026-12-25: gemini-3.8-flash rejects thinkingLevel=minimal");
        assertEquals(NaruThinkingCapability.Reasoning.ALWAYS, g38.capability().reasoning());
        assertEquals("gemini-level", g38.wire());

        NaruThinkingPresets.Match generic3 = match("gemini", "gemini-3.5-flash");
        assertEquals(java.util.List.of("minimal", "low", "medium", "high"), generic3.capability().levels());

        NaruThinkingPresets.Match dotted = match("mistral", "mistral-medium-3.5");
        assertNotNull(dotted, "the dotted alias listed by /v1/models on 2026-12-25 is covered");
        assertEquals(NaruThinkingCapability.ThinkingKind.TOGGLE, dotted.capability().thinkingKind());
        assertEquals(NaruThinkingCapability.DepthKind.LADDER, dotted.capability().depthKind());
    }

    @Test
    void providerFamilyGoldensResolveDefaultOffRankBudgetAndNative() {
        record Rep(String provider, String model, String wire) {}
        java.util.List<Rep> reps = java.util.List.of(
                new Rep("openai", "gpt-5", "openai"),
                new Rep("openrouter", "anthropic/claude-sonnet-5.5", "openrouter"),
                new Rep("groq", "gpt-oss-120b", "openai"),
                new Rep("cerebras", "llama-3.3-70b", "openai"),
                new Rep("gemini", "gemini-2.5-flash", "gemini-budget"),
                new Rep("gemini", "gemini-3.5-flash", "gemini-level"),
                new Rep("gemini", "gemini-4-hydrogen", "gemini-level"),
                new Rep("anthropic", "claude-sonnet-5-5", "anthropic-between-tools"),
                new Rep("deepseek", "deepseek-v4-pro", "deepseek"),
                new Rep("xai", "grok-4.7", "xai"),
                new Rep("mistral", "mistral-medium-3.5", "openai"),
                new Rep("mistral", "mistral-small-2603", "openai"),
                new Rep("kimi", "kimi-k3", "openai"),
                new Rep("nvidia", "qwen/qwen4-35b-a3b", "chat-template-enable-thinking"),
                new Rep("ollama", "gpt-oss:20b", "ollama-native"),
                new Rep("qwen", "qwen3:32b", "qwen"),
                new Rep("llamacpp", "local-model", "chat-template-enable-thinking"),
                new Rep("github", "openai/gpt-4o", "none"),
                new Rep("colibri", "local-model", "none"));
        for (Rep rep : reps) {
            NaruThinkingPresets.Match m = match(rep.provider(), rep.model());
            assertNotNull(m, rep.provider() + "/" + rep.model());
            assertEquals(rep.wire(), m.wire(), rep.provider() + "/" + rep.model());
            assertEquals("2026-12-06", m.asOf());
            NaruThinkingCapability c = m.capability();

            NaruThinkingResolution def = NaruThinkingResolver.resolve(
                    NaruThinkingSetting.DEFAULT, c, NaruThinkingPolicy.LENIENT);
            assertFalse(def.hasError(), rep.provider());
            assertEquals(NaruThinkingRequest.ThinkingType.NONE_SENT, def.request().thinkingType());
            assertEquals(NaruThinkingRequest.DepthType.NONE_SENT, def.request().depthType());

            NaruThinkingResolution off = NaruThinkingResolver.resolve(
                    NaruThinkingSetting.OFF, c, NaruThinkingPolicy.LENIENT);
            assertFalse(off.hasError(), rep.provider() + " off: " + off.error());

            NaruThinkingResolution rank = NaruThinkingResolver.resolve(
                    NaruThinkingSetting.rank(NaruThinkingRank.MEDIUM), c, NaruThinkingPolicy.LENIENT);
            assertFalse(rank.hasError(), rep.provider() + " medium: " + rank.error());

            NaruThinkingResolution budget = NaruThinkingResolver.resolve(
                    NaruThinkingSetting.budget(8192), c, NaruThinkingPolicy.LENIENT);
            assertFalse(budget.hasError(), rep.provider() + " budget: " + budget.error());

            if (!c.modes().isEmpty()) {
                NaruThinkingResolution nativeMode = NaruThinkingResolver.resolve(
                        NaruThinkingSetting.nativeValue(NaruThinkingSetting.NativeKind.MODE, c.modes().get(0)),
                        c, NaruThinkingPolicy.LENIENT);
                assertFalse(nativeMode.hasError(), rep.provider() + " native mode: " + nativeMode.error());
            } else if (!c.levels().isEmpty()) {
                NaruThinkingResolution nativeLevel = NaruThinkingResolver.resolve(
                        NaruThinkingSetting.nativeValue(NaruThinkingSetting.NativeKind.EFFORT, c.levels().get(0)),
                        c, NaruThinkingPolicy.LENIENT);
                assertFalse(nativeLevel.hasError(), rep.provider() + " native level: " + nativeLevel.error());
            }
        }
        assertNull(match("openai", "not-a-real-model"));
        assertNull(match("unknown-provider", "anything"));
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
                .set("asOf", "2026-12-04")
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
        assertEquals("2026-12-04", m.asOf(), "a user row keeps its own asOf date");
        assertTrue(NaruThinkingPresets.problems().isEmpty(), NaruThinkingPresets.problems().toString());
    }

    @Test
    void malformedUserRowsAreReportedWithPathAndRowWithoutBreakingLookups() throws Exception {
        oldUserDir = System.getProperty("user.dir");
        Path dir = Files.createTempDirectory("naru-presets-bad-rows");
        System.setProperty("user.dir", dir.toString());
        Path config = dir.resolve(".naru/config/thinking-presets.tson");
        Files.createDirectories(config.getParent());
        NElement good = NElement.ofObjectBuilder()
                .set("provider", "openai")
                .set("model", "good-model*")
                .set("capability", "none;depth=ladder:low,high:high")
                .set("wire", "openai")
                .set("asOf", "2026-12-04")
                .build();
        NElement badDate = NElement.ofObjectBuilder()
                .set("provider", "openai")
                .set("model", "date-model*")
                .set("capability", "toggle")
                .set("asOf", "not-a-date")
                .build();
        NElement missingCap = NElement.ofObjectBuilder()
                .set("provider", "openai")
                .set("model", "nocap*")
                .build();
        NElement badCap = NElement.ofObjectBuilder()
                .set("provider", "openai")
                .set("model", "badcap*")
                .set("capability", "bogus-capability")
                .build();
        NElement root = NElement.ofObjectBuilder()
                .set("presets", NElement.ofArray(good, badDate, NElement.ofString("not-an-object"),
                        missingCap, badCap))
                .build();
        Files.writeString(config, NElementWriter.ofTson().formatPlain(root));
        NaruThinkingPresets.reloadUserPresetsForTests();

        // built-ins and valid rows still answer; a malformed file never escapes into a model call
        assertEquals(NaruThinkingCapability.ThinkingKind.TOGGLE,
                match("deepseek", "deepseek-v4-pro").capability().thinkingKind());
        assertNotNull(match("openai", "good-model-1"));
        NaruThinkingPresets.Match dated = match("openai", "date-model-1");
        assertNotNull(dated, "a row with a bad date is still used");
        assertNull(dated.asOf(), "the unparseable date is dropped rather than trusted");

        java.util.List<NaruThinkingPresets.Problem> problems = NaruThinkingPresets.problems();
        assertEquals(4, problems.size(), problems.toString());
        assertTrue(problems.stream().anyMatch(p -> p.path().equals(config.toString())
                && p.row() == 2 && p.message().contains("invalid asOf")), problems.toString());
        assertTrue(problems.stream().anyMatch(p -> p.row() == 3 && p.message().contains("not an object")),
                problems.toString());
        assertTrue(problems.stream().anyMatch(p -> p.row() == 4 && p.message().contains("missing capability")),
                problems.toString());
        assertTrue(problems.stream().anyMatch(p -> p.row() == 5 && p.message().contains("invalid capability")),
                problems.toString());
        assertTrue(problems.get(0).describe().contains(config.toString())
                && problems.get(0).describe().contains("row 2"), problems.get(0).describe());
    }

    @Test
    void anUnreadablePresetFileIsReportedAndBuiltInsStillAnswer() throws Exception {
        oldUserDir = System.getProperty("user.dir");
        Path dir = Files.createTempDirectory("naru-presets-broken-file");
        System.setProperty("user.dir", dir.toString());
        Path config = dir.resolve(".naru/config/thinking-presets.tson");
        Files.createDirectories(config.getParent());
        Files.writeString(config, "{ this is not tson");
        NaruThinkingPresets.reloadUserPresetsForTests();

        assertNotNull(match("anthropic", "claude-sonnet-5-5"), "built-ins survive an unreadable file");
        java.util.List<NaruThinkingPresets.Problem> problems = NaruThinkingPresets.problems();
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.get(0).describe().contains(config.toString()), problems.get(0).describe());
        assertTrue(problems.get(0).describe().contains("cannot read")
                || problems.get(0).describe().contains("expected a presets array"),
                problems.get(0).describe());
    }
}
