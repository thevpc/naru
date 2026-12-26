package net.thevpc.naru.desktop.ui;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JSlider;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/** Full-client-area settings surface. Categories are a stable home for future preferences. */
public final class SettingsPane extends JPanel {

    /** One theme choice: its label and the preference stored for it. */
    public record Theme(String name, String value) {
        @Override
        public String toString() {
            return name;
        }
    }

    public static final List<Theme> THEMES = List.of(
            new Theme("Follow system", "system"),
            new Theme("Graphite (dark)", "dark"),
            new Theme("Paper (light)", "light"));

    public SettingsPane(String selectedTheme, Consumer<String> onThemeChanged, int selectedFontScale,
                        IntConsumer onFontScaleChanged, Runnable back, Supplier<NaruWorkspace> workspace,
                        Supplier<NaruSession> liveSession) {
        super(new BorderLayout());
        setBorder(BorderFactory.createEmptyBorder(UiTheme.SPACE_5, UiTheme.SPACE_5,
                UiTheme.SPACE_5, UiTheme.SPACE_5));
        JPanel header = new JPanel(new BorderLayout(UiTheme.SPACE_5, 0));
        JLabel title = new JLabel("Settings");
        UiFonts.apply(title, UiFonts.TITLE, Font.BOLD);
        JButton close = new JButton(IconFactory.of(IconFactory.Kind.CHEVRON_RIGHT));
        close.setMargin(new java.awt.Insets(7, 12, 7, 12));
        close.setToolTipText("Back to workspace");
        close.getAccessibleContext().setAccessibleName("Back to workspace");
        close.addActionListener(e -> back.run());
        header.add(title, BorderLayout.WEST);
        header.add(close, BorderLayout.EAST);
        JPanel headerWrap = new JPanel(new BorderLayout());
        headerWrap.add(header, BorderLayout.CENTER);
        headerWrap.setBorder(BorderFactory.createEmptyBorder(0, 0, UiTheme.SPACE_4, 0));
        add(headerWrap, BorderLayout.NORTH);

        JPanel navigation = new JPanel(new BorderLayout());
        JList<String> sections = new JList<>(new String[]{"Appearance", "Sessions", "Models", "Advanced"});
        UiFonts.apply(sections, UiFonts.BODY, Font.PLAIN);
        sections.setSelectedIndex(0);
        sections.setFixedCellHeight(sections.getFontMetrics(sections.getFont()).getHeight() + 14);
        sections.setBorder(BorderFactory.createEmptyBorder(UiTheme.SPACE_2, 0, 0, 0));
        navigation.add(sections, BorderLayout.NORTH);
        navigation.setPreferredSize(new java.awt.Dimension(
                Math.max(180, sections.getFontMetrics(sections.getFont())
                        .stringWidth("Appearance") + 64), 100));

        CardLayout cards = new CardLayout();
        JPanel pageArea = new JPanel(cards);

        pageArea.add(appearance(selectedTheme, onThemeChanged, selectedFontScale, onFontScaleChanged), "Appearance");
        pageArea.add(sessions(), "Sessions");
        ModelProvidersPane modelsPane = new ModelProvidersPane(() -> {
            NaruWorkspace w = workspace.get();
            return w == null ? null : w.projectDirectory();
        }, new SessionModelRegistrations(liveSession));
        modelsPane.setBorder(BorderFactory.createEmptyBorder(UiTheme.SPACE_4, UiTheme.SPACE_4,
                UiTheme.SPACE_4, UiTheme.SPACE_4));
        pageArea.add(modelsPane, "Models");
        WorkspaceEnvPane envPane = new WorkspaceEnvPane(workspace, liveSession);
        envPane.setBorder(BorderFactory.createEmptyBorder(UiTheme.SPACE_4, UiTheme.SPACE_4,
                UiTheme.SPACE_4, UiTheme.SPACE_4));
        pageArea.add(envPane, "Advanced");

        sections.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                String chosen = sections.getSelectedValue();
                if (chosen != null) {
                    cards.show(pageArea, chosen);
                }
            }
        });
        JPanel page = new JPanel(new BorderLayout(UiTheme.SPACE_5, 0));
        page.add(navigation, BorderLayout.WEST);
        page.add(pageArea, BorderLayout.CENTER);
        add(page, BorderLayout.CENTER);
    }

    private static JPanel appearance(String selectedTheme, Consumer<String> onThemeChanged,
                                     int selectedFontScale, IntConsumer onFontScaleChanged) {
        JPanel appearance = new JPanel(new BorderLayout(UiTheme.SPACE_3, UiTheme.SPACE_3));
        appearance.setBorder(BorderFactory.createEmptyBorder(UiTheme.SPACE_4, UiTheme.SPACE_4,
                UiTheme.SPACE_4, UiTheme.SPACE_4));
        JLabel heading = new JLabel("Appearance");
        UiFonts.apply(heading, UiFonts.SUBTITLE, Font.BOLD);
        JLabel copy = new JLabel("Choose a theme and text size. NARU remembers them for the next launch.");
        UiFonts.apply(copy, UiFonts.BODY, Font.PLAIN);
        copy.setForeground(UiTheme.textMuted());

        JComboBox<Theme> theme = new JComboBox<>(THEMES.toArray(Theme[]::new));
        theme.setEditable(false);
        theme.setName("naru-theme");
        theme.getAccessibleContext().setAccessibleName("Theme");
        theme.setRenderer(new DefaultListCellRenderer() {
            @Override
            public java.awt.Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                   boolean selected, boolean focus) {
                super.getListCellRendererComponent(list, value, index, selected, focus);
                setBorder(BorderFactory.createEmptyBorder(5, 8, 5, 8));
                return this;
            }
        });
        Theme preset = themeFor(selectedTheme);
        theme.setSelectedItem(preset);
        theme.addActionListener(e -> {
            Theme t = (Theme) theme.getSelectedItem();
            if (t != null) {
                onThemeChanged.accept(t.value());
            }
        });

        JPanel selector = new JPanel(new GridLayout(0, 1, 0, UiTheme.SPACE_3));
        selector.add(row("Theme", theme));

        JLabel sizeLabel = new JLabel("Text size · " + selectedFontScale + "%");
        sizeLabel.getAccessibleContext().setAccessibleName("Text size");
        JSlider fontScale = new JSlider(net.thevpc.naru.desktop.NaruDesktop.MIN_FONT_SCALE,
                net.thevpc.naru.desktop.NaruDesktop.MAX_FONT_SCALE, selectedFontScale);
        fontScale.setName("naru-font-scale");
        fontScale.setMajorTickSpacing(25);
        fontScale.setMinorTickSpacing(5);
        fontScale.setPaintTicks(true);
        fontScale.setSnapToTicks(true);
        fontScale.getAccessibleContext().setAccessibleName("Text size");
        fontScale.addChangeListener(e -> {
            sizeLabel.setText("Text size · " + fontScale.getValue() + "%");
            if (!fontScale.getValueIsAdjusting()) {
                onFontScaleChanged.accept(fontScale.getValue());
            }
        });
        JButton reset = new JButton("Reset");
        reset.setToolTipText("Reset text size to 100%");
        reset.getAccessibleContext().setAccessibleName("Reset text size");
        reset.addActionListener(e -> {
            fontScale.setValue(100);
            if (fontScale.getValue() != 100) {
                onFontScaleChanged.accept(100);
            }
            sizeLabel.setText("Text size · 100%");
        });
        JPanel sizeControls = new JPanel(new BorderLayout(UiTheme.SPACE_2, 0));
        sizeControls.add(fontScale, BorderLayout.CENTER);
        sizeControls.add(reset, BorderLayout.EAST);
        JPanel sizeRow = new JPanel(new BorderLayout(UiTheme.SPACE_3, 0));
        sizeRow.add(sizeLabel, BorderLayout.WEST);
        sizeRow.add(sizeControls, BorderLayout.CENTER);
        selector.add(sizeRow);

        JCheckBox reduceMotion = new JCheckBox("Reduce motion");
        reduceMotion.setName("naru-reduce-motion");
        reduceMotion.getAccessibleContext().setAccessibleName("Reduce motion");
        reduceMotion.setToolTipText("Turn off hover fades and UI motion");
        reduceMotion.setOpaque(false);
        reduceMotion.setSelected(net.thevpc.naru.desktop.NaruDesktop.reduceMotion());
        reduceMotion.addActionListener(e -> net.thevpc.naru.desktop.NaruDesktop.setReduceMotion(reduceMotion.isSelected()));
        selector.add(reduceMotion);

        JPanel texts = new JPanel(new BorderLayout(0, UiTheme.SPACE_1));
        texts.add(heading, BorderLayout.NORTH);
        texts.add(copy, BorderLayout.SOUTH);
        JPanel content = new JPanel(new BorderLayout(0, UiTheme.SPACE_5));
        content.add(texts, BorderLayout.NORTH);
        content.add(selector, BorderLayout.CENTER);
        appearance.add(content, BorderLayout.NORTH);
        return appearance;
    }

    private static JPanel sessions() {
        JPanel panel = new JPanel(new BorderLayout(0, UiTheme.SPACE_2));
        panel.setBorder(BorderFactory.createEmptyBorder(UiTheme.SPACE_4, UiTheme.SPACE_4,
                UiTheme.SPACE_4, UiTheme.SPACE_4));
        JLabel heading = new JLabel("Sessions");
        UiFonts.apply(heading, UiFonts.SUBTITLE, Font.BOLD);
        JLabel note = new JLabel("Ctrl+N starts a new session · F2 renames the selected one · Ctrl+L focuses the composer.");
        UiFonts.apply(note, UiFonts.BODY, Font.PLAIN);
        note.setForeground(UiTheme.textMuted());
        panel.add(heading, BorderLayout.NORTH);
        panel.add(note, BorderLayout.CENTER);
        return panel;
    }

    private static JPanel row(String label, java.awt.Component control) {
        JPanel row = new JPanel(new BorderLayout(UiTheme.SPACE_4, 0));
        JLabel l = new JLabel(label);
        UiFonts.apply(l, UiFonts.BODY, Font.PLAIN);
        l.setLabelFor(control);
        row.add(l, BorderLayout.WEST);
        row.add(control, BorderLayout.CENTER);
        return row;
    }

    /** Map a stored preference (including a legacy FlatLaf class name) to the combo entry. */
    static Theme themeFor(String selectedTheme) {
        String value = selectedTheme == null ? "system" : selectedTheme.trim().toLowerCase(Locale.ROOT);
        for (Theme t : THEMES) {
            if (t.value().equals(value)) {
                return t;
            }
        }
        if (value.contains("dark") || value.contains("darcula")) {
            return THEMES.get(1);
        }
        if (value.contains("light")) {
            return THEMES.get(2);
        }
        return THEMES.get(0);
    }
}
