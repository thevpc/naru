package net.thevpc.naru.desktop;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.KeyStroke;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DesktopKeybindsTest {

    @AfterEach
    void restore() {
        DesktopKeybinds.resetAll();
    }

    @Test
    void defaultsAndOverridesAreReadBack() {
        DesktopKeybinds.resetAll();
        assertEquals(KeyStroke.getKeyStroke("control L"),
                DesktopKeybinds.stroke(DesktopKeybinds.FOCUS_COMPOSER));
        assertTrue(DesktopKeybinds.set(DesktopKeybinds.FOCUS_COMPOSER, "alt K"));
        assertEquals(KeyStroke.getKeyStroke("alt K"),
                DesktopKeybinds.stroke(DesktopKeybinds.FOCUS_COMPOSER));
        assertEquals("alt K", DesktopKeybinds.displayStroke(DesktopKeybinds.FOCUS_COMPOSER));
    }

    @Test
    void invalidStrokeIsRejectedAndParsingRejectsMissingKey() {
        DesktopKeybinds.resetAll();
        assertFalse(DesktopKeybinds.set(DesktopKeybinds.NEW_SESSION, "control"));
        assertFalse(DesktopKeybinds.set(DesktopKeybinds.NEW_SESSION, "not a key"));
        assertEquals(KeyStroke.getKeyStroke("control N"),
                DesktopKeybinds.stroke(DesktopKeybinds.NEW_SESSION));
        assertNull(DesktopKeybinds.parse("shift"));
        assertTrue(DesktopKeybinds.parseResult("ctrl+shift+p").ok());
        assertTrue(DesktopKeybinds.parseResult("F6").ok());
    }

    @Test
    void resetRestoresTheDefault() {
        DesktopKeybinds.set(DesktopKeybinds.SETTINGS, "alt S");
        DesktopKeybinds.reset(DesktopKeybinds.SETTINGS);
        assertEquals(KeyStroke.getKeyStroke("control COMMA"),
                DesktopKeybinds.stroke(DesktopKeybinds.SETTINGS));
    }
}
