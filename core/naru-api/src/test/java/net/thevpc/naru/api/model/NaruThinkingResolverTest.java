package net.thevpc.naru.api.model;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NaruThinkingResolverTest {

    private static final NaruThinkingCapability NONE = NaruThinkingCapability.none();
    private static final NaruThinkingCapability TOGGLE = NaruThinkingCapability.builder()
            .reasoning(NaruThinkingCapability.Reasoning.OPTIONAL)
            .thinksByDefault(true).canDisable(true)
            .thinking(NaruThinkingCapability.ThinkingKind.TOGGLE)
            .exposure(NaruThinkingCapability.Exposure.NATIVE).build();
    private static final NaruThinkingCapability ALWAYS_TOGGLE = NaruThinkingCapability.builder()
            .reasoning(NaruThinkingCapability.Reasoning.ALWAYS)
            .thinksByDefault(true).canDisable(false)
            .thinking(NaruThinkingCapability.ThinkingKind.TOGGLE)
            .exposure(NaruThinkingCapability.Exposure.NATIVE).build();
    private static final NaruThinkingCapability LADDER = NaruThinkingCapability.builder()
            .reasoning(NaruThinkingCapability.Reasoning.OPTIONAL)
            .thinksByDefault(true).canDisable(true)
            .ladder("medium", "low", "medium", "high")
            .exposure(NaruThinkingCapability.Exposure.NATIVE).build();
    private static final NaruThinkingCapability LADDER_TWO = NaruThinkingCapability.builder()
            .reasoning(NaruThinkingCapability.Reasoning.ALWAYS)
            .thinksByDefault(true).canDisable(false)
            .ladder("low", "low", "high")
            .exposure(NaruThinkingCapability.Exposure.NATIVE).build();
    private static final NaruThinkingCapability BUDGET = NaruThinkingCapability.builder()
            .reasoning(NaruThinkingCapability.Reasoning.OPTIONAL)
            .thinksByDefault(false).canDisable(true)
            .budget(0, 24576, 8192, true)
            .exposure(NaruThinkingCapability.Exposure.SUMMARY).build();
    private static final NaruThinkingCapability MODES = NaruThinkingCapability.builder()
            .reasoning(NaruThinkingCapability.Reasoning.ALWAYS)
            .thinksByDefault(true).canDisable(true)
            .modes("adaptive", "adaptive", "between_tools")
            .ladder("high", "low", "medium", "high")
            .depthScope(NaruThinkingCapability.Scope.WHOLE_RESPONSE)
            .exposure(NaruThinkingCapability.Exposure.SUMMARY).build();

    private static NaruThinkingResolution r(NaruThinkingSetting setting, NaruThinkingCapability capability,
                                            NaruThinkingPolicy policy) {
        return NaruThinkingResolver.resolve(setting, capability, policy);
    }

    @Test
    void defaultSendsNothingEverywhere() {
        for (NaruThinkingCapability c : List.of(NONE, TOGGLE, LADDER, BUDGET, MODES)) {
            NaruThinkingResolution r = r(NaruThinkingSetting.DEFAULT, c, NaruThinkingPolicy.STRICT);
            assertEquals(NaruThinkingRequest.ThinkingType.NONE_SENT, r.request().thinkingType());
            assertEquals(NaruThinkingRequest.DepthType.NONE_SENT, r.request().depthType());
            assertNull(r.error());
        }
    }

    @Test
    void exactRankOnLadder() {
        NaruThinkingResolution r = r(NaruThinkingSetting.rank(NaruThinkingRank.HIGH), LADDER,
                NaruThinkingPolicy.LENIENT);
        assertEquals("high", r.request().level());
        assertEquals(NaruThinkingExactness.EXACT, r.depthExactness());
    }

    @Test
    void proportionalRankRoundsHalfDown() {
        // low,high has two rungs; medium is halfway and ties go down.
        NaruThinkingResolution medium = r(NaruThinkingSetting.rank(NaruThinkingRank.MEDIUM),
                LADDER_TWO, NaruThinkingPolicy.LENIENT);
        assertEquals("low", medium.request().level());
        assertEquals(NaruThinkingExactness.APPROXIMATE, medium.depthExactness());

        NaruThinkingResolution high = r(NaruThinkingSetting.rank(NaruThinkingRank.HIGH),
                LADDER_TWO, NaruThinkingPolicy.LENIENT);
        assertEquals("high", high.request().level());
        // `high` is literally a rung, so it is exact even though it is also a rank.
        assertEquals(NaruThinkingExactness.EXACT, high.depthExactness());
    }

    @Test
    void rankBudgetUsesDefaultTableAndClamps() {
        NaruThinkingResolution r = r(NaruThinkingSetting.rank(NaruThinkingRank.HIGH), BUDGET,
                NaruThinkingPolicy.LENIENT);
        assertEquals(NaruThinkingRequest.DepthType.BUDGET, r.request().depthType());
        assertEquals(16384, r.request().budget());
        assertEquals(NaruThinkingExactness.APPROXIMATE, r.depthExactness());

        NaruThinkingCapability tiny = NaruThinkingCapability.builder()
                .reasoning(NaruThinkingCapability.Reasoning.OPTIONAL)
                .thinksByDefault(false).canDisable(true)
                .budget(0, 1024, 0, false)
                .exposure(NaruThinkingCapability.Exposure.SUMMARY).build();
        NaruThinkingResolution clamped = r(NaruThinkingSetting.rank(NaruThinkingRank.MAX), tiny,
                NaruThinkingPolicy.LENIENT);
        assertEquals(1024, clamped.request().budget());
        assertEquals(NaruThinkingExactness.COERCED, clamped.depthExactness());
        assertFalse(clamped.warnings().isEmpty());
    }

    @Test
    void offUsesExplicitDisabledWhenPossible() {
        NaruThinkingResolution r = r(NaruThinkingSetting.OFF, TOGGLE, NaruThinkingPolicy.LENIENT);
        assertEquals(NaruThinkingRequest.ThinkingType.DISABLED, r.request().thinkingType());
        assertTrue(r.warnings().isEmpty());

        NaruThinkingResolution budget = r(NaruThinkingSetting.OFF, BUDGET, NaruThinkingPolicy.LENIENT);
        assertEquals(NaruThinkingRequest.DepthType.BUDGET, budget.request().depthType());
        assertEquals(0, budget.request().budget());
    }

    @Test
    void offOnAlwaysModelCoercesToLowestDepth() {
        NaruThinkingResolution r = r(NaruThinkingSetting.OFF, ALWAYS_TOGGLE,
                NaruThinkingPolicy.LENIENT);
        assertEquals(NaruThinkingRequest.ThinkingType.ENABLED, r.request().thinkingType());
        assertEquals(NaruThinkingExactness.COERCED, r.thinkingExactness());
        assertFalse(r.warnings().isEmpty());

        NaruThinkingResolution strict = r(NaruThinkingSetting.OFF, ALWAYS_TOGGLE,
                NaruThinkingPolicy.STRICT);
        assertNotNull(strict.error());
    }

    @Test
    void autoUsesAdaptiveModeOrDynamicBudget() {
        NaruThinkingResolution modes = r(NaruThinkingSetting.AUTO, MODES, NaruThinkingPolicy.LENIENT);
        assertEquals(NaruThinkingRequest.ThinkingType.MODE, modes.request().thinkingType());
        assertEquals("adaptive", modes.request().mode());

        NaruThinkingResolution budget = r(NaruThinkingSetting.AUTO, BUDGET, NaruThinkingPolicy.LENIENT);
        assertEquals(NaruThinkingRequest.DepthType.BUDGET, budget.request().depthType());
        assertEquals(-1, budget.request().budget());

        NaruThinkingResolution nothing = r(NaruThinkingSetting.AUTO, TOGGLE, NaruThinkingPolicy.LENIENT);
        assertTrue(nothing.warnings().isEmpty());
        assertFalse(nothing.notes().isEmpty());
    }

    @Test
    void toggleRankAboveMinimalIsCoerced() {
        NaruThinkingResolution minimal = r(NaruThinkingSetting.rank(NaruThinkingRank.MINIMAL),
                TOGGLE, NaruThinkingPolicy.LENIENT);
        assertEquals(NaruThinkingExactness.EXACT, minimal.thinkingExactness());
        NaruThinkingResolution high = r(NaruThinkingSetting.rank(NaruThinkingRank.HIGH),
                TOGGLE, NaruThinkingPolicy.LENIENT);
        assertEquals(NaruThinkingRequest.ThinkingType.ENABLED, high.request().thinkingType());
        assertEquals(NaruThinkingExactness.COERCED, high.thinkingExactness());
    }

    @Test
    void nativeValuesAreValidatedAndUnknownIsAnInputError() {
        NaruThinkingResolution ok = r(NaruThinkingSetting.nativeValue(
                NaruThinkingSetting.NativeKind.EFFORT, "high"), LADDER, NaruThinkingPolicy.LENIENT);
        assertEquals("high", ok.request().level());
        assertNull(ok.error());

        NaruThinkingResolution bad = r(NaruThinkingSetting.nativeValue("ultra"), LADDER,
                NaruThinkingPolicy.LENIENT);
        assertNotNull(bad.error());
        assertTrue(bad.error().contains("low"));

        NaruThinkingResolution stored = NaruThinkingResolver.resolveStored(
                NaruThinkingSetting.nativeValue("ultra"), LADDER, NaruThinkingPolicy.LENIENT);
        assertNull(stored.error());
        assertEquals(NaruThinkingRequest.ThinkingType.NONE_SENT, stored.request().thinkingType());
        assertFalse(stored.notes().isEmpty());
    }

    @Test
    void budgetOnLadderIsCoercedAndClampedBudgetIsCoerced() {
        NaruThinkingResolution ladder = r(NaruThinkingSetting.budget(9000), LADDER,
                NaruThinkingPolicy.LENIENT);
        assertEquals(NaruThinkingRequest.DepthType.LEVEL, ladder.request().depthType());
        assertEquals(NaruThinkingExactness.COERCED, ladder.depthExactness());

        NaruThinkingResolution clamped = r(NaruThinkingSetting.budget(999999), BUDGET,
                NaruThinkingPolicy.LENIENT);
        assertEquals(24576, clamped.request().budget());
        assertEquals(NaruThinkingExactness.COERCED, clamped.depthExactness());

        NaruThinkingResolution strict = r(NaruThinkingSetting.budget(999999), BUDGET,
                NaruThinkingPolicy.STRICT);
        assertNotNull(strict.error());
    }

    @Test
    void sameRankKeepsMeaningAcrossShapes() {
        for (NaruThinkingCapability c : List.of(LADDER, BUDGET, TOGGLE)) {
            NaruThinkingResolution r = r(NaruThinkingSetting.rank(NaruThinkingRank.HIGH), c,
                    NaruThinkingPolicy.LENIENT);
            assertFalse(r.hasError(), c.toString());
        }
    }
}
