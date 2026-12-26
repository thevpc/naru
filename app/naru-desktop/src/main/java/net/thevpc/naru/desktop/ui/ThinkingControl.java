package net.thevpc.naru.desktop.ui;

import net.thevpc.naru.api.model.NaruThinkingCapability;
import net.thevpc.naru.api.model.NaruThinkingExactness;
import net.thevpc.naru.api.model.NaruThinkingPolicy;
import net.thevpc.naru.api.model.NaruThinkingRank;
import net.thevpc.naru.api.model.NaruThinkingResolution;
import net.thevpc.naru.api.model.NaruThinkingResolver;
import net.thevpc.naru.api.model.NaruThinkingSetting;
import net.thevpc.naru.api.model.NaruThinkingSupport;
import net.thevpc.naru.api.task.NaruTask;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Font;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One capability-driven thinking control.
 *
 * <p>The stops are fixed NARU values, not provider vocabulary. Unsupported
 * stops stay visible and are marked approximate/ignored. The depth part is
 * disabled while thinking is off only when depth applies to thinking alone; a
 * {@code WHOLE_RESPONSE} depth axis stays usable.
 */
public final class ThinkingControl extends JPanel {

    static final String NATIVE_MODES_GROUP = "-- thinking modes --";
    static final String NATIVE_LEVELS_GROUP = "-- effort / depth levels --";

    private final JLabel caption = new JLabel("Thinking");
    private final JLabel source = new JLabel(" ");
    private final JComboBox<String> stops = new JComboBox<>();
    private final JTextField budget = new JTextField(7);
    private final JComboBox<String> nativeValues = new JComboBox<>();
    private final JLabel effective = new JLabel(" ");
    private final JLabel exactness = new JLabel(" ");
    private final JLabel warning = new JLabel(" ");

    private NaruTask task;
    private NaruThinkingCapability capability = NaruThinkingCapability.none();
    private boolean updating;
    /** Base stop label -> the label shown (with an approximate/coerced/ignored marker). */
    private final Map<String, String> stopLabels = new LinkedHashMap<>();
    /** Base stop labels this model cannot honor at all. */
    private final java.util.Set<String> ignoredStops = new java.util.LinkedHashSet<>();
    /** Last typed budget/native value per model, kept when switching models in this control. */
    private final Map<String, String> rememberedBudget = new LinkedHashMap<>();
    private final Map<String, String> rememberedNative = new LinkedHashMap<>();
    private String lastModelKey;
    private boolean modelChanged;

    public ThinkingControl() {
        super(new BorderLayout());
        setOpaque(false);

        stops.setFont(stops.getFont().deriveFont(Font.PLAIN, 11f));
        stops.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean selected, boolean focused) {
                JLabel label = (JLabel) super.getListCellRendererComponent(
                        list, value, index, selected, focused);
                if (!selected && ignoredStops.contains(baseOf(String.valueOf(value)))) {
                    label.setForeground(javax.swing.UIManager.getColor("Label.disabledForeground"));
                }
                return label;
            }
        });
        nativeValues.setFont(nativeValues.getFont().deriveFont(Font.PLAIN, 11f));
        nativeValues.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean selected, boolean focused) {
                JLabel label = (JLabel) super.getListCellRendererComponent(
                        list, value, index, selected, focused);
                if (isNativeGroup(String.valueOf(value))) {
                    label.setForeground(UiPalette.muted());
                    label.setFont(label.getFont().deriveFont(Font.BOLD));
                }
                return label;
            }
        });
        budget.setFont(budget.getFont().deriveFont(Font.PLAIN, 11f));
        budget.setToolTipText("Thinking-token budget, applied as budget:<tokens>");
        effective.setFont(effective.getFont().deriveFont(Font.PLAIN, 10f));
        exactness.setFont(exactness.getFont().deriveFont(Font.PLAIN, 10f));
        exactness.setForeground(UiPalette.muted());
        exactness.setToolTipText("Exactness per axis; approximate/coerced axes are named here and in the tooltip");
        exactness.getAccessibleContext().setAccessibleName("Thinking exactness");
        source.setFont(source.getFont().deriveFont(Font.PLAIN, 10f));
        source.setForeground(UiPalette.muted());
        source.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(UiPalette.border(), 1, true),
                BorderFactory.createEmptyBorder(0, 4, 0, 4)));
        source.setToolTipText("Where the thinking setting comes from");
        warning.setFont(warning.getFont().deriveFont(Font.PLAIN, 10f));
        warning.setForeground(new java.awt.Color(180, 95, 60));

        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        row.setOpaque(false);
        row.add(caption);
        row.add(source);
        row.add(stops);
        row.add(budget);
        row.add(nativeValues);
        row.add(effective);
        row.add(exactness);
        row.add(warning);
        add(row, BorderLayout.CENTER);
        setBorder(BorderFactory.createEmptyBorder());

        stops.addActionListener(e -> {
            if (updating || task == null) return;
            String s = String.valueOf(stops.getSelectedItem());
            String base = baseOf(s);
            if (ignoredStops.contains(base)) {
                // A stop this model cannot honor is disabled, not silently accepted.
                warning.setText("this model cannot honor '" + base + "'");
                updating = true;
                try {
                    stops.setSelectedItem(stopLabels.getOrDefault(
                            baseLabel(NaruThinkingSupport.setting(task)), ""));
                } finally {
                    updating = false;
                }
                return;
            }
            NaruThinkingSetting setting = parseStop(base);
            if (setting != null) {
                apply(setting);
            }
        });
        nativeValues.addActionListener(e -> {
            if (updating || task == null) return;
            String s = String.valueOf(nativeValues.getSelectedItem());
            if (s == null || s.isBlank() || s.startsWith("native:(") || isNativeGroup(s)) return;
            NaruThinkingSetting setting = null;
            if (s.startsWith("native:mode=")) {
                setting = NaruThinkingSetting.nativeValue(NaruThinkingSetting.NativeKind.MODE,
                        s.substring("native:mode=".length()));
            } else if (s.startsWith("native:")) {
                setting = NaruThinkingSetting.nativeValue(
                        NaruThinkingSetting.NativeKind.EFFORT,
                        s.substring("native:".length()));
            }
            if (setting != null) {
                rememberedNative.put(modelKey(task), s);
                apply(setting);
            }
        });
        budget.addActionListener(e -> {
            if (updating || task == null) return;
            String text = budget.getText() == null ? "" : budget.getText().trim();
            if (text.isEmpty()) return;
            try {
                int n = text.startsWith("budget:") ? Integer.parseInt(text.substring(7).trim())
                        : Integer.parseInt(text);
                rememberedBudget.put(modelKey(task), text);
                apply(NaruThinkingSetting.budget(n));
            } catch (RuntimeException ex) {
                warning.setText("invalid budget");
            }
        });
    }

    private static boolean isNativeGroup(String value) {
        return NATIVE_MODES_GROUP.equals(value) || NATIVE_LEVELS_GROUP.equals(value);
    }

    private static String modelKey(NaruTask task) {
        if (task == null || task.model() == null) return "";
        return String.valueOf(task.model().provider()) + "/" + String.valueOf(task.model().model());
    }

    private static String exactnessText(NaruThinkingResolution resolution) {
        if (resolution == null || resolution.request() == null) return " ";
        List<String> parts = new ArrayList<>();
        NaruThinkingExactness tex = resolution.request().thinkingExactness();
        NaruThinkingExactness dex = resolution.request().depthExactness();
        if (tex != null && tex != NaruThinkingExactness.EXACT) {
            parts.add("thinking: " + tex.name().toLowerCase(java.util.Locale.ROOT));
        }
        if (dex != null && dex != NaruThinkingExactness.EXACT) {
            parts.add("depth: " + dex.name().toLowerCase(java.util.Locale.ROOT));
        }
        return parts.isEmpty() ? " " : String.join(" · ", parts);
    }

    private void rememberCurrentFields(String key) {
        if (key == null || key.isEmpty()) return;
        rememberedBudget.put(key, budget.getText() == null ? "" : budget.getText().trim());
        String nativeItem = String.valueOf(nativeValues.getSelectedItem());
        if (nativeItem != null && !nativeItem.isBlank() && !nativeItem.startsWith("native:(")
                && !isNativeGroup(nativeItem)) {
            rememberedNative.put(key, nativeItem);
        }
    }

    private static NaruThinkingSetting parseStop(String s) {
        if (s == null) return null;
        if (s.startsWith("default")) return NaruThinkingSetting.DEFAULT;
        if (s.equals("off")) return NaruThinkingSetting.OFF;
        if (s.equals("auto")) return NaruThinkingSetting.AUTO;
        NaruThinkingRank rank = NaruThinkingRank.parse(s);
        return rank == null ? null : NaruThinkingSetting.rank(rank);
    }

    /** Drops a trailing " (approximate)" / " (ignored)" marker. */
    private static String baseOf(String label) {
        if (label == null) return "";
        int i = label.indexOf(" (");
        return i < 0 ? label : label.substring(0, i);
    }

    /** The base label for a current setting, so the selection survives a rebuild. */
    private String baseLabel(NaruThinkingSetting setting) {
        if (setting == null) return capability.defaultLabel();
        switch (setting.form()) {
            case OFF:
                return "off";
            case AUTO:
                return "auto";
            case RANK:
                return setting.rank().wireName();
            case DEFAULT:
            case BUDGET:
            case NATIVE:
            default:
                return capability.defaultLabel();
        }
    }

    public void setTask(NaruTask task) {
        this.task = task;
        refresh();
    }

    public void refresh() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::refresh);
            return;
        }
        NaruTask t = task;
        updating = true;
        try {
            String mk = modelKey(t);
            modelChanged = !java.util.Objects.equals(lastModelKey, mk);
            if (modelChanged) {
                rememberCurrentFields(lastModelKey);
                lastModelKey = mk;
            }
            if (t == null) {
                capability = NaruThinkingCapability.none();
                rebuild(null, null);
                effective.setText("no task");
                exactness.setText(" ");
                source.setText("none");
                source.setToolTipText("Thinking setting source: none");
                source.getAccessibleContext().setAccessibleName("Thinking source: none");
                warning.setText(" ");
                return;
            }
            capability = NaruThinkingSupport.lookup(t.session(), t.model(), false).capability();
            NaruThinkingSetting setting = NaruThinkingSupport.setting(t);
            NaruThinkingResolution resolution = NaruThinkingSupport.resolution(t);
            rebuild(setting, resolution);
            String eff = resolution.request().format();
            effective.setText(eff);
            exactness.setText(exactnessText(resolution));
            String src = NaruThinkingSupport.source(t);
            source.setText(src);
            source.setToolTipText("Thinking setting source: " + src);
            source.getAccessibleContext().setAccessibleName("Thinking source: " + src);
            String w = resolution.error();
            if (w == null && !resolution.warnings().isEmpty()) {
                w = resolution.warnings().get(0);
            }
            warning.setText(w == null ? " " : w);
            NaruThinkingPolicy policy = NaruThinkingPolicy.from(t);
            String tip = resolution.summary()
                    + (policy == NaruThinkingPolicy.STRICT ? "; policy: strict" : "");
            setToolTipText("<html>" + escape(tip) + "</html>");
        } finally {
            updating = false;
        }
    }

    private void rebuild(NaruThinkingSetting setting, NaruThinkingResolution resolution) {
        stopLabels.clear();
        ignoredStops.clear();
        List<String> bases = new ArrayList<>();
        bases.add(capability.defaultLabel());
        bases.add("off");
        bases.add("auto");
        for (NaruThinkingRank rank : NaruThinkingRank.values()) {
            bases.add(rank.wireName());
        }
        List<String> items = new ArrayList<>();
        NaruThinkingPolicy policy = task == null ? NaruThinkingPolicy.LENIENT
                : NaruThinkingPolicy.from(task);
        for (String base : bases) {
            NaruThinkingSetting candidate = parseStop(base);
            String label = base;
            if (candidate != null && capability != null) {
                NaruThinkingResolution r = NaruThinkingResolver.resolve(
                        candidate, capability, policy);
                NaruThinkingExactness tex = r.request().thinkingExactness();
                NaruThinkingExactness dex = r.request().depthExactness();
                if (tex == NaruThinkingExactness.IGNORED || dex == NaruThinkingExactness.IGNORED) {
                    ignoredStops.add(base);
                    label = base + " (ignored)";
                } else if (tex == NaruThinkingExactness.APPROXIMATE
                        || dex == NaruThinkingExactness.APPROXIMATE) {
                    label = base + " (approximate)";
                } else if (tex == NaruThinkingExactness.COERCED
                        || dex == NaruThinkingExactness.COERCED) {
                    label = base + " (coerced)";
                }
            }
            stopLabels.put(base, label);
            items.add(label);
        }
        stops.setModel(new javax.swing.DefaultComboBoxModel<>(items.toArray(new String[0])));

        List<String> natives = new ArrayList<>();
        natives.add("native:(" + capability.nativeValues(NaruThinkingSetting.NativeKind.ANY).size() + ")");
        if (!capability.modes().isEmpty()) {
            natives.add(NATIVE_MODES_GROUP);
            for (String m : capability.modes()) {
                natives.add("native:mode=" + m);
            }
        }
        if (!capability.levels().isEmpty()) {
            natives.add(NATIVE_LEVELS_GROUP);
            for (String l : capability.levels()) {
                natives.add("native:" + l);
            }
        }
        nativeValues.setModel(new javax.swing.DefaultComboBoxModel<>(natives.toArray(new String[0])));
        String mk = modelKey(task);

        if (setting != null) {
            switch (setting.form()) {
                case DEFAULT:
                    stops.setSelectedItem(stopLabels.get(capability.defaultLabel()));
                    break;
                case OFF:
                    stops.setSelectedItem(stopLabels.get("off"));
                    break;
                case AUTO:
                    stops.setSelectedItem(stopLabels.get("auto"));
                    break;
                case RANK:
                    stops.setSelectedItem(stopLabels.get(setting.rank().wireName()));
                    break;
                case BUDGET:
                    budget.setText(String.valueOf(setting.budget()));
                    rememberedBudget.put(mk, String.valueOf(setting.budget()));
                    break;
                case NATIVE:
                    if (setting.nativeKind() == NaruThinkingSetting.NativeKind.MODE) {
                        nativeValues.setSelectedItem("native:mode=" + setting.nativeValue());
                    } else {
                        nativeValues.setSelectedItem("native:" + setting.nativeValue());
                    }
                    break;
                default:
                    break;
            }
        }
        if (modelChanged && (setting == null || setting.form() != NaruThinkingSetting.Form.BUDGET)) {
            budget.setText(rememberedBudget.getOrDefault(mk, ""));
        }
        if (setting == null && !modelChanged) {
            budget.setText("");
        }
        if (modelChanged && (setting == null || setting.form() != NaruThinkingSetting.Form.NATIVE)) {
            String previousNative = rememberedNative.get(mk);
            if (previousNative != null && natives.contains(previousNative)) {
                nativeValues.setSelectedItem(previousNative);
            } else {
                nativeValues.setSelectedIndex(0);
            }
        }

        boolean off = setting != null && setting.isOff();
        boolean depthThinkingOnly = capability.depthScope()
                == NaruThinkingCapability.Scope.THINKING_ONLY;
        boolean depthEnabled = !(off && depthThinkingOnly);
        stops.setEnabled(capability.thinkingKind() != NaruThinkingCapability.ThinkingKind.NONE
                || capability.depthKind() != NaruThinkingCapability.DepthKind.NONE);
        budget.setEnabled(depthEnabled && capability.depthKind() != NaruThinkingCapability.DepthKind.NONE);
        nativeValues.setEnabled(depthEnabled
                && !capability.nativeValues(NaruThinkingSetting.NativeKind.ANY).isEmpty());
        // Approximate/ignored markers remain visible in the effective label and
        // tooltip rather than removing choices.
        if (resolution != null) {
            effective.setForeground(resolution.request().isExact()
                    ? javax.swing.UIManager.getColor("Label.foreground")
                    : javax.swing.UIManager.getColor("Label.disabledForeground"));
        }
    }

    private void apply(NaruThinkingSetting setting) {
        if (updating || task == null) return;
        NaruThinkingResolution r = task.thinking(setting);
        if (r.hasError()) {
            // Re-read first so the combo shows the stored setting again, then keep the strict
            // refusal visible instead of letting refresh() overwrite it with the old warning.
            refresh();
            warning.setText(r.error());
            return;
        }
        refresh();
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\n", "<br>");
    }
}
