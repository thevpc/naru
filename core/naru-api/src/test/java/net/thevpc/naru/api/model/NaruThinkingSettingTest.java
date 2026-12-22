package net.thevpc.naru.api.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class NaruThinkingSettingTest {

    @Test
    void everyFormRoundTrips() {
        for (NaruThinkingSetting setting : new NaruThinkingSetting[]{
                NaruThinkingSetting.DEFAULT,
                NaruThinkingSetting.OFF,
                NaruThinkingSetting.AUTO,
                NaruThinkingSetting.rank(NaruThinkingRank.MINIMAL),
                NaruThinkingSetting.rank(NaruThinkingRank.LOW),
                NaruThinkingSetting.rank(NaruThinkingRank.MEDIUM),
                NaruThinkingSetting.rank(NaruThinkingRank.HIGH),
                NaruThinkingSetting.rank(NaruThinkingRank.MAX),
                NaruThinkingSetting.budget(0),
                NaruThinkingSetting.budget(8192),
                NaruThinkingSetting.nativeValue("xhigh"),
                NaruThinkingSetting.nativeValue(NaruThinkingSetting.NativeKind.EFFORT, "xhigh"),
                NaruThinkingSetting.nativeValue(NaruThinkingSetting.NativeKind.MODE, "between_tools")
        }) {
            String text = setting.format();
            assertEquals(setting, NaruThinkingSetting.parse(text), text);
            assertEquals(text, NaruThinkingSetting.parse(text).format(), text);
        }
    }

    @Test
    void bareNumbersAreRejectedButStoredOnesMigrate() {
        assertThrows(RuntimeException.class, () -> NaruThinkingSetting.parse("8192"));
        assertEquals(NaruThinkingSetting.budget(8192),
                NaruThinkingSetting.parseStored("8192").setting());
        assertEquals(NaruThinkingSetting.AUTO, NaruThinkingSetting.parseStored("on").setting());
        assertEquals(NaruThinkingSetting.OFF, NaruThinkingSetting.parseStored("false").setting());
        assertEquals(NaruThinkingSetting.DEFAULT,
                NaruThinkingSetting.parseStored("turbo").setting());
    }

    @Test
    void nativeDisambiguation() {
        assertEquals("native:xhigh", NaruThinkingSetting.parse("native:xhigh").format());
        assertEquals("native:effort=xhigh",
                NaruThinkingSetting.parse("native:effort=xhigh").format());
        assertEquals("native:mode=between_tools",
                NaruThinkingSetting.parse("native:mode=between_tools").format());
    }

    @Test
    void malformedValuesListTheForms() {
        RuntimeException e = assertThrows(RuntimeException.class,
                () -> NaruThinkingSetting.parse("budget:abc"));
        org.junit.jupiter.api.Assertions.assertTrue(e.getMessage().contains("budget:"));
        assertThrows(RuntimeException.class, () -> NaruThinkingSetting.parse(""));
        assertThrows(RuntimeException.class, () -> NaruThinkingSetting.parse("budget:-1"));
    }
}
