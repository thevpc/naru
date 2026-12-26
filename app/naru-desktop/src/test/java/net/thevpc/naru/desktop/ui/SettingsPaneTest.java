package net.thevpc.naru.desktop.ui;

import net.thevpc.naru.desktop.NaruDesktop;
import net.thevpc.nuts.Nuts;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JSlider;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Settings exposes the theme preference, text size and reduce-motion control the plan asks for. */
class SettingsPaneTest {

    private static JComboBox<?> themeCombo;
    private static JSlider slider;
    private static JButton reset;
    private static JCheckBox reduceMotion;

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    private SettingsPane build(List<String> themes, List<Integer> scales) throws Exception {
        SettingsPane[] holder = new SettingsPane[1];
        onEdt(() -> holder[0] = new SettingsPane("dark", themes::add, 100, scales::add,
                () -> { }, () -> null, () -> null));
        return holder[0];
    }

    @Test
    void sectionsThemesTextSizeAndReduceMotionArePresent() throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(), "widgets need a toolkit");
        List<String> themes = new ArrayList<>();
        List<Integer> scales = new ArrayList<>();
        SettingsPane pane = build(themes, scales);

        onEdt(() -> {
            JList<?> nav = first(pane, JList.class, c -> true);
            assertNotNull(nav);
            List<String> sections = new ArrayList<>();
            for (int i = 0; i < nav.getModel().getSize(); i++) {
                sections.add(String.valueOf(nav.getModel().getElementAt(i)));
            }
            assertEquals(List.of("Appearance", "Sessions", "Models", "Advanced"), sections);

            themeCombo = first(pane, JComboBox.class, c -> "naru-theme".equals(c.getName()));
            assertNotNull(themeCombo, "theme picker");
            List<String> names = new ArrayList<>();
            for (int i = 0; i < themeCombo.getItemCount(); i++) {
                names.add(String.valueOf(themeCombo.getItemAt(i)));
            }
            assertEquals(List.of("Follow system", "Graphite (dark)", "Paper (light)"), names);
            assertTrue(themeCombo.getSelectedItem().toString().contains("Graphite"),
                    "the stored dark preference preselects the dark side");

            slider = first(pane, JSlider.class, c -> "naru-font-scale".equals(c.getName()));
            assertNotNull(slider);
            reset = first(pane, JButton.class, b -> "Reset".equals(b.getText()));
            assertNotNull(reset, "Text size has a Reset action");
            reduceMotion = first(pane, JCheckBox.class, c -> "naru-reduce-motion".equals(c.getName()));
            assertNotNull(reduceMotion, "Reduce motion switch");
            assertNotNull(reduceMotion.getToolTipText());
            assertNotNull(reduceMotion.getAccessibleContext().getAccessibleName());
            assertTrue(first(pane, JLabel.class, l -> String.valueOf(l.getText()).startsWith("Text size")) != null,
                    "the slider is labelled Text size");

            themeCombo.setSelectedIndex(0);
            assertEquals(List.of("system"), themes);
            themeCombo.setSelectedIndex(2);
            assertEquals(List.of("system", "light"), themes);

            slider.setValue(130);
            assertTrue(scales.contains(130), "dragging reports the new text size: " + scales);
            scales.clear();
            slider.setValue(120);
            scales.clear();
            reset.doClick();
            assertEquals(100, slider.getValue());
            assertTrue(scales.contains(100), "Reset applies 100%: " + scales);
        });
    }

    @Test
    void reduceMotionTogglesThePersistedPreferenceAndRestoresIt() throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(), "widgets need a toolkit");
        boolean original = NaruDesktop.reduceMotion();
        try {
            SettingsPane pane = build(new ArrayList<>(), new ArrayList<>());
            onEdt(() -> {
                JCheckBox box = first(pane, JCheckBox.class, c -> "naru-reduce-motion".equals(c.getName()));
                assertNotNull(box);
                box.doClick();
                assertEquals(!original, NaruDesktop.reduceMotion());
            });
        } finally {
            NaruDesktop.setReduceMotion(original);
        }
    }

    private static <T extends Component> T first(Container root, Class<T> type,
                                                 java.util.function.Predicate<T> match) {
        for (Component c : root.getComponents()) {
            if (type.isInstance(c) && match.test(type.cast(c))) {
                return type.cast(c);
            }
            if (c instanceof Container inner) {
                T found = first(inner, type, match);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static void onEdt(Runnable body) throws Exception {
        SwingUtilities.invokeAndWait(body);
    }
}
