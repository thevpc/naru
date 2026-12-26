package net.thevpc.naru.api.model;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The configurable rank-to-budget table: valid overrides change the resolved budget, clamping is
 * still reported as coerced, and a malformed table keeps the safe defaults while recording why.
 */
class NaruThinkingTuningTest {

    private static final NaruThinkingCapability BUDGET = NaruThinkingCapability.builder()
            .reasoning(NaruThinkingCapability.Reasoning.OPTIONAL)
            .thinksByDefault(false).canDisable(true)
            .budget(0, 24576, 8192, true)
            .exposure(NaruThinkingCapability.Exposure.SUMMARY).build();

    @Test
    void aConfiguredTableChangesTheRankBudget() {
        NaruThinkingTuning tuning = NaruThinkingTuning.parse("high:12000,low:2048");
        assertTrue(tuning.warnings().isEmpty());
        assertEquals(12000, tuning.budgetForRank(NaruThinkingRank.HIGH));
        assertEquals(2048, tuning.budgetForRank(NaruThinkingRank.LOW));
        assertEquals(8192, tuning.budgetForRank(NaruThinkingRank.MEDIUM),
                "a level not overridden keeps its documented default");

        NaruThinkingResolution r = NaruThinkingResolver.resolve(
                NaruThinkingSetting.rank(NaruThinkingRank.HIGH), BUDGET, NaruThinkingPolicy.LENIENT, tuning);
        assertEquals(12000, r.request().budget());
        assertEquals(NaruThinkingExactness.APPROXIMATE, r.depthExactness());
        assertTrue(r.warnings().isEmpty());
    }

    @Test
    void clampingStillMarksCoercedWithTheOverriddenBudget() {
        NaruThinkingTuning tuning = NaruThinkingTuning.parse("high:100000");
        NaruThinkingResolution r = NaruThinkingResolver.resolve(
                NaruThinkingSetting.rank(NaruThinkingRank.HIGH), BUDGET, NaruThinkingPolicy.LENIENT, tuning);
        assertEquals(24576, r.request().budget());
        assertEquals(NaruThinkingExactness.COERCED, r.depthExactness());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("rank budget 100000")), r.warnings().toString());
    }

    @Test
    void aMalformedEntryWarnsAndKeepsTheDefaultsAndValidEntries() {
        NaruThinkingTuning tuning = NaruThinkingTuning.parse("high:12000,broken,low:-5,medium:abc,max:");
        assertEquals(12000, tuning.budgetForRank(NaruThinkingRank.HIGH),
                "the valid entry still applies");
        assertEquals(4096, tuning.budgetForRank(NaruThinkingRank.LOW),
                "a negative value is ignored, leaving the default");
        assertEquals(8192, tuning.budgetForRank(NaruThinkingRank.MEDIUM), "non-numeric is ignored");
        assertEquals(32768, tuning.budgetForRank(NaruThinkingRank.MAX), "missing value is ignored");
        List<String> warnings = tuning.warnings();
        assertEquals(4, warnings.size(), warnings.toString());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("broken")), warnings.toString());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("low:-5")), warnings.toString());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("medium:abc")), warnings.toString());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("max:")), warnings.toString());
    }

    @Test
    void toggleWithADepthAxisDoesNotClaimItOnlySupportsOnOff() {
        NaruThinkingCapability both = NaruThinkingCapability.builder()
                .reasoning(NaruThinkingCapability.Reasoning.OPTIONAL)
                .thinksByDefault(false).canDisable(true)
                .thinking(NaruThinkingCapability.ThinkingKind.TOGGLE)
                .budget(0, 32768, 8192, false)
                .exposure(NaruThinkingCapability.Exposure.SUMMARY).build();
        NaruThinkingResolution r = NaruThinkingResolver.resolve(
                NaruThinkingSetting.rank(NaruThinkingRank.HIGH), both, NaruThinkingPolicy.LENIENT);
        assertEquals(NaruThinkingRequest.DepthType.BUDGET, r.request().depthType());
        assertEquals(16384, r.request().budget());
        assertTrue(r.warnings().isEmpty(), r.warnings().toString());
    }

    @Test
    void blankInputLeavesDefaultsSilent() {
        NaruThinkingTuning tuning = NaruThinkingTuning.parse("  ");
        assertEquals(NaruThinkingTuning.defaults().budgetForRank(NaruThinkingRank.HIGH),
                tuning.budgetForRank(NaruThinkingRank.HIGH));
        assertTrue(tuning.warnings().isEmpty());
    }
}
