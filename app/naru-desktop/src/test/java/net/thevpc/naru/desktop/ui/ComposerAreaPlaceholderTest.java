package net.thevpc.naru.desktop.ui;

import net.thevpc.naru.api.registry.NaruLineCompletion;
import net.thevpc.nuts.Nuts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The composer's hint is part of the field being usable when it is empty. It must not disappear
 * just because the composer owns the keyboard: opening a session can focus the empty field, and a
 * hint that only comes back after clicking a tag chip reads as an input whose text vanished.
 */
class ComposerAreaPlaceholderTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    private static ComposerArea newComposer() {
        NaruLineCompletion.Result empty = new NaruLineCompletion.Result(List.of(), "", 0, 0, false);
        return new ComposerArea((line, caret) -> empty);
    }

    @Test
    void anEmptyComposerAlwaysAsksForItsHintRegardlessOfFocus() {
        ComposerArea area = newComposer();
        assertTrue(area.showsPlaceholder(), "an empty composer shows the hint even while it owns focus");
        area.setText("ask about the build");
        assertFalse(area.showsPlaceholder(), "typed text replaces the hint");
        area.setText("");
        assertTrue(area.showsPlaceholder(), "clearing the field brings the hint back");
    }
}
