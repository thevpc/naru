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

    private final JComboBox<String> stops = new JComboBox<>();
    private final JTextField budget = new JTextField(7);
    private final JComboBox<String> nativeValues = new JComboBox<>();
    private final JLabel effective = new JLabel(" ");
    private final JLabel warning = new JLabel(" ");

    private NaruTask task;
    private NaruThinkingCapability capability = NaruThinkingCapability.none();
    private boolean updating;
    /** Base stop label -> the label shown (with an approximate/ignored marker). */
    private final Map<String, String> stopLabels = new LinkedHashMap<>();
    /** Base stop labels this model cannot honor at all. */
    private final java.util.Set<String> ignoredStops = new java.util.LinkedHashSet<>();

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
        budget.setFont(budget.getFont().deriveFont(Font.PLAIN, 11f));
        budget.setToolTipText("Thinking-token budget, applied as budget:<tokens>");
        effective.setFont(effective.getFont().deriveFont(Font.PLAIN, 10f));
        warning.setFont(warning.getFont().deriveFont(Font.PLAIN, 10f));
        warning.setForeground(new java.awt.Color(180, 95, 60));

        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        row.setOpaque(false);
        row.add(new JLabel("Thinking"));
        row.add(stops);
        row.add(budget);
        row.add(nativeValues);
        row.add(effective);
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
            if (s == null || s.isBlank() || s.startsWith("native:(")) return;
            if (s.startsWith("native:mode=")) {
                apply(NaruThinkingSetting.nativeValue(NaruThinkingSetting.NativeKind.MODE,
                        s.substring("native:mode=".length())));
            } else if (s.startsWith("native:")) {
                apply(NaruThinkingSetting.nativeValue(
                        NaruThinkingSetting.NativeKind.EFFORT,
                        s.substring("native:".length())));
            }
        });
        budget.addActionListener(e -> {
            if (updating || task == null) return;
            String text = budget.getText().trim();
            if (text.isEmpty()) return;
            try {
                int n = text.startsWith("budget:") ? Integer.parseInt(text.substring(7).trim())
                        : Integer.parseInt(text);
                apply(NaruThinkingSetting.budget(n));
            } catch (RuntimeException ex) {
                warning.setText("invalid budget");
            }
        });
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
            if (t == null) {
                capability = NaruThinkingCapability.none();
                rebuild(null, null);
                effective.setText("no task");
                warning.setText(" ");
                return;
            }
            capability = NaruThinkingSupport.lookup(t.session(), t.model(), false).capability();
            NaruThinkingSetting setting = NaruThinkingSupport.setting(t);
            NaruThinkingResolution resolution = NaruThinkingSupport.resolution(t);
            rebuild(setting, resolution);
            String eff = resolution.request().format();
            effective.setText(eff);
            String w = resolution.error();
            if (w == null && !resolution.warnings().isEmpty()) {
                w = resolution.warnings().get(0);
            }
            warning.setText(w == null ? " " : w);
            setToolTipText("<html>" + escape(resolution.summary()) + "</html>");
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
                }
            }
            stopLabels.put(base, label);
            items.add(label);
        }
        stops.setModel(new javax.swing.DefaultComboBoxModel<>(items.toArray(new String[0])));

        List<String> natives = new ArrayList<>();
        natives.add("native:(" + capability.nativeValues(NaruThinkingSetting.NativeKind.ANY).size() + ")");
        for (String m : capability.modes()) {
            natives.add("native:mode=" + m);
        }
        for (String l : capability.levels()) {
            natives.add("native:" + l);
        }
        nativeValues.setModel(new javax.swing.DefaultComboBoxModel<>(natives.toArray(new String[0])));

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
            warning.setText(r.error());
            refresh();
            return;
        }
        refresh();
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\n", "<br>");
    }
}
