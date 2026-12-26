package net.thevpc.naru.desktop.ui;

import org.junit.jupiter.api.Test;

import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.Color;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The palette contract: both sides meet the plan's contrast targets, the active palette follows
 * the installed panel surface, and theme listeners are notified and removable.
 */
class UiThemeTest {

    @Test
    void bothPalettesMeetTheContrastTargets() {
        for (UiTheme.Mode mode : UiTheme.Mode.values()) {
            UiTheme.Palette p = UiTheme.palette(mode);
            assertTrue(UiTheme.contrast(p.text(), p.canvas()) >= 4.5,
                    mode + " body text on canvas");
            assertTrue(UiTheme.contrast(p.text(), p.surface()) >= 4.5,
                    mode + " body text on surface");
            assertTrue(UiTheme.contrast(p.textMuted(), p.canvas()) >= 4.5,
                    mode + " muted text on canvas");
            assertTrue(UiTheme.contrast(p.textMuted(), p.surface()) >= 4.5,
                    mode + " muted text on surface");
            for (Color role : new Color[]{p.accent(), p.success(), p.warning(), p.danger(), p.info()}) {
                assertTrue(UiTheme.contrast(role, p.surface()) >= 3.0,
                        mode + " state/icon role " + role + " on surface");
            }
            assertTrue(UiTheme.contrast(p.onAccent(), p.accent()) >= 3.0,
                    mode + " text on accent");
        }
    }

    @Test
    void theActivePaletteFollowsThePanelBackground() {
        Object previous = UIManager.put("Panel.background", UiTheme.graphite().canvas());
        try {
            assertTrue(UiTheme.isDark(), "a dark canvas selects Graphite");
            assertEquals(UiTheme.Mode.DARK, UiTheme.mode());
            assertEquals(UiTheme.graphite().accent(), UiTheme.accent());

            UIManager.put("Panel.background", UiTheme.paper().canvas());
            assertFalse(UiTheme.isDark(), "a light canvas selects Paper");
            assertEquals(UiTheme.Mode.LIGHT, UiTheme.mode());
            assertEquals(UiTheme.paper().accent(), UiTheme.accent());
        } finally {
            UIManager.put("Panel.background", previous);
        }
    }

    @Test
    void switchingThePaletteUpdatesExistingPanelsThroughUIResources() throws Exception {
        Map<Object, Object> saved = new HashMap<>();
        for (Object key : UIManager.getDefaults().keySet()) {
            saved.put(key, UIManager.get(key));
        }
        try {
            UiTheme.installIntoUIManager(UiTheme.Mode.LIGHT);
            JPanel panel = new JPanel();
            assertEquals(UiTheme.paper().canvas(), panel.getBackground(),
                    "a panel created under a theme paints the token canvas");
            UiTheme.installIntoUIManager(UiTheme.Mode.DARK);
            SwingUtilities.invokeAndWait(() -> SwingUtilities.updateComponentTreeUI(panel));
            assertEquals(UiTheme.graphite().canvas(), panel.getBackground(),
                    "switching the palette must update panels that already exist, not only new ones");
        } finally {
            for (Object key : UIManager.getDefaults().keySet()) {
                if (saved.containsKey(key)) {
                    UIManager.put(key, saved.get(key));
                } else {
                    UIManager.getDefaults().remove(key);
                }
            }
        }
    }

    @Test
    void listenersAreNotifiedAndRemovable() {
        AtomicInteger calls = new AtomicInteger();
        Runnable listener = calls::incrementAndGet;
        UiTheme.addListener(listener);
        try {
            UiTheme.fireChanged();
            assertEquals(1, calls.get());
            UiTheme.removeListener(listener);
            UiTheme.fireChanged();
            assertEquals(1, calls.get(), "a removed listener is no longer called");
        } finally {
            UiTheme.removeListener(listener);
        }
    }

    @Test
    void systemPreferenceCanBePinnedForDeterministicLaunches() {
        String previous = System.getProperty("naru.desktop.systemDark");
        try {
            System.setProperty("naru.desktop.systemDark", "true");
            assertTrue(UiTheme.systemPrefersDark());
            System.setProperty("naru.desktop.systemDark", "false");
            assertFalse(UiTheme.systemPrefersDark());
        } finally {
            if (previous == null) {
                System.clearProperty("naru.desktop.systemDark");
            } else {
                System.setProperty("naru.desktop.systemDark", previous);
            }
        }
    }

    @Test
    void layoutTokensMatchThePlanGrid() {
        assertEquals(240, UiTheme.RAIL_WIDTH);
        assertEquals(48, UiTheme.TITLE_BAR_HEIGHT);
        assertEquals(920, UiTheme.TRANSCRIPT_MEASURE);
        assertEquals(4, UiTheme.SPACE_1);
        assertEquals(48, UiTheme.SPACE_7);
        assertEquals(12, UiTheme.RADIUS_PANEL);
    }

    @Test
    void installingAPaletteWritesTheTokensIntoUIManagerAndRestoresCleanly() {
        Map<Object, Object> saved = new HashMap<>();
        for (Object key : UIManager.getDefaults().keySet()) {
            saved.put(key, UIManager.get(key));
        }
        try {
            UiTheme.installIntoUIManager(UiTheme.Mode.DARK);
            assertEquals(UiTheme.Mode.DARK, UiTheme.mode());
            assertEquals(UiTheme.graphite().canvas(), UIManager.getColor("Panel.background"));
            assertEquals(UiTheme.graphite().accent(), UIManager.getColor("Component.focusColor"));
            assertEquals(UiTheme.graphite().surface(), UIManager.getColor("List.background"));

            UiTheme.installIntoUIManager(UiTheme.Mode.LIGHT);
            assertEquals(UiTheme.Mode.LIGHT, UiTheme.mode());
            assertEquals(UiTheme.paper().surface(), UIManager.getColor("List.background"));
            assertEquals(UiTheme.paper().accent(), UIManager.getColor("Component.accentColor"));
            assertEquals(UiTheme.paper().canvas(), UIManager.getColor("Panel.background"));
        } finally {
            for (Object key : UIManager.getDefaults().keySet()) {
                if (saved.containsKey(key)) {
                    UIManager.put(key, saved.get(key));
                } else {
                    UIManager.getDefaults().remove(key);
                }
            }
        }
    }
}
