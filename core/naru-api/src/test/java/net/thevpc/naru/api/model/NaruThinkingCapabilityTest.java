package net.thevpc.naru.api.model;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NaruThinkingCapabilityTest {

    @Test
    void declarationRoundTripsBothAxesAndModifiers() {
        NaruThinkingCapability c = NaruThinkingCapability.builder()
                .reasoning(NaruThinkingCapability.Reasoning.ALWAYS)
                .thinksByDefault(true)
                .canDisable(true)
                .modes("adaptive", "adaptive", "between_tools")
                .depthScope(NaruThinkingCapability.Scope.WHOLE_RESPONSE)
                .ladder("high", "low", "medium", "high", "xhigh", "max")
                .noneIsOff(false)
                .exposure(NaruThinkingCapability.Exposure.SUMMARY)
                .wire("anthropic-effort")
                .build();
        NaruThinkingCapability parsed = NaruThinkingCapability.parse(c.toString());
        assertEquals(c, parsed);
        assertEquals(NaruThinkingCapability.Scope.WHOLE_RESPONSE, parsed.depthScope());
        assertEquals("high", parsed.defaultLevel());
        assertEquals("adaptive", parsed.defaultMode());
    }

    @Test
    void fusedCapabilityCanCarryToggleAndLadder() {
        NaruThinkingCapability c = NaruThinkingCapability.parse(
                "toggle;depth=ladder:low,high:high;reasoning=optional;thinks-by-default");
        assertEquals(NaruThinkingCapability.ThinkingKind.TOGGLE, c.thinkingKind());
        assertEquals(NaruThinkingCapability.DepthKind.LADDER, c.depthKind());
        assertTrue(c.thinksByDefault());
    }

    @Test
    void explicitRankMappingSurvives() {
        NaruThinkingCapability c = NaruThinkingCapability.parse(
                "none;depth=ladder:low,high:high;reasoning=optional;map=minimal=low,max=high");
        assertEquals("low", c.rankMapping().get(NaruThinkingRank.MINIMAL));
        assertEquals("high", c.rankMapping().get(NaruThinkingRank.MAX));
    }

    @Test
    void reasoningAndAxesAreIndependent() {
        NaruThinkingCapability alwaysNoControl = NaruThinkingCapability.builder()
                .reasoning(NaruThinkingCapability.Reasoning.ALWAYS)
                .thinksByDefault(true)
                .canDisable(false)
                .build();
        assertEquals(NaruThinkingCapability.ThinkingKind.NONE, alwaysNoControl.thinkingKind());
        assertEquals(NaruThinkingCapability.DepthKind.NONE, alwaysNoControl.depthKind());
        assertTrue(alwaysNoControl.isThinking());
        assertFalse(alwaysNoControl.canDisable());
        assertEquals("default (on)", alwaysNoControl.defaultLabel());

        NaruThinkingCapability plain = NaruThinkingCapability.none();
        assertFalse(plain.isThinking());
        assertEquals("default (off)", plain.defaultLabel());
    }
}
