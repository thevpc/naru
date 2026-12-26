package net.thevpc.naru.desktop.ui;

import net.thevpc.naru.desktop.model.EventLogModel;
import net.thevpc.naru.desktop.util.EventLogText;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Font;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The session event log inside the Inspect panel (plan Phase 3 / E4): every engine event the
 * session retained, newest first, with its full payload and delivery state.
 *
 * <p>The pane is only a view over {@link EventLogModel}; resync and replay semantics live there.
 * A filter narrows by sequence, name, task or payload text, and a selection the reader made is
 * preserved while newer events arrive above it.
 */
public final class EventLogPane extends JPanel implements EventLogModel.Listener {

    private final EventLogModel model;
    private final DefaultListModel<EventLogModel.Row> rows = new DefaultListModel<>();
    private final JList<EventLogModel.Row> list = new JList<>(rows);
    private final JTextField filter = new JTextField();
    private final JButton resync = new JButton("Resync");
    private final JLabel summary = new JLabel(" ");
    private final JLabel footer = new JLabel(" ");
    private final JTextArea detail = TextAreas.readOnly();
    private boolean refreshing;

    public EventLogPane(EventLogModel model) {
        super(new BorderLayout());
        this.model = model;
        buildUi();
        model.addListener(this);
        eventLogChanged();
    }

    private void buildUi() {
        filter.putClientProperty("JTextField.placeholderText", "Filter event, #task, payload…");
        filter.setToolTipText("Match sequence, event name, task id or payload text");
        filter.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { eventLogChanged(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { eventLogChanged(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { eventLogChanged(); }
        });

        resync.setToolTipText("Reload every event the engine still retains and reconcile the cursor");
        resync.getAccessibleContext().setAccessibleName("Resync session events");
        resync.setFocusable(false);
        resync.addActionListener(e -> resync());

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        actions.add(resync);
        JPanel controls = new JPanel(new BorderLayout(4, 0));
        controls.add(filter, BorderLayout.CENTER);
        controls.add(actions, BorderLayout.EAST);
        controls.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));

        summary.setBorder(BorderFactory.createEmptyBorder(2, 6, 0, 6));
        UiFonts.apply(summary, UiFonts.SECONDARY, Font.PLAIN);
        summary.setForeground(UiPalette.muted());
        summary.getAccessibleContext().setAccessibleName("Event log summary");

        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new RowRenderer());
        UiFonts.applyMono(list, UiFonts.BODY, Font.PLAIN);
        list.addListSelectionListener(e -> {
            if (!refreshing && !e.getValueIsAdjusting()) {
                showDetail();
            }
        });

        JSplitPane split = SplitPanes.vertical(
                new JScrollPane(list), new JScrollPane(detail));
        split.setResizeWeight(0.45);
        split.setDividerLocation(0.45);
        detail.setMinimumSize(new java.awt.Dimension(0, 24));

        footer.setBorder(BorderFactory.createEmptyBorder(2, 6, 3, 6));
        UiFonts.apply(footer, UiFonts.CAPTION, Font.PLAIN);
        footer.setForeground(UiPalette.muted());
        footer.getAccessibleContext().setAccessibleName("Event log status");

        JPanel head = new JPanel(new BorderLayout());
        head.add(summary, BorderLayout.NORTH);
        head.add(controls, BorderLayout.SOUTH);
        add(head, BorderLayout.NORTH);
        add(split, BorderLayout.CENTER);
        add(footer, BorderLayout.SOUTH);
    }

    @Override
    public void eventLogChanged() {
        rebuildRows();
        updateFooter();
        showDetail();
    }

    private void rebuildRows() {
        EventLogModel.Row selected = list.getSelectedValue();
        Long selectedSeq = selected == null ? null : selected.seq();
        boolean atHead = selected == null || list.getSelectedIndex() <= 0;
        String query = filter.getText().trim().toLowerCase(Locale.ROOT);
        List<EventLogModel.Row> source = model.rows();
        refreshing = true;
        try {
            rows.clear();
            for (int i = source.size() - 1; i >= 0; i--) {
                EventLogModel.Row row = source.get(i);
                if (query.isEmpty() || row.filterKey().contains(query)) {
                    rows.addElement(row);
                }
            }
            if (rows.isEmpty()) {
                list.clearSelection();
            } else if (atHead) {
                list.setSelectedIndex(0);
                list.ensureIndexIsVisible(0);
            } else if (selectedSeq != null) {
                int found = indexOf(selectedSeq);
                if (found >= 0) {
                    list.setSelectedIndex(found);
                    list.ensureIndexIsVisible(found);
                } else {
                    list.clearSelection();
                }
            }
        } finally {
            refreshing = false;
        }
        updateSummary();
    }

    private int indexOf(long seq) {
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).seq() == seq) {
                return i;
            }
        }
        return -1;
    }

    private void updateSummary() {
        int total = model.rows().size();
        List<EventLogModel.Row> source = model.rows();
        Set<Long> tasks = new HashSet<>();
        for (EventLogModel.Row r : source) {
            if (!r.sessionScoped()) {
                tasks.add(r.sourceTid());
            }
        }
        StringBuilder sb = new StringBuilder();
        if (!model.isAttached() && total == 0) {
            sb.append("No event log attached");
        } else {
            sb.append(total).append(" event").append(total == 1 ? "" : "s");
            if (rows.size() != total) {
                sb.append(" · ").append(rows.size()).append(" shown");
            }
            sb.append(" · ").append(tasks.size()).append(" task").append(tasks.size() == 1 ? "" : "s")
                    .append(" · cursor #").append(model.cursor());
        }
        summary.setText(sb.toString());
    }

    private void updateFooter() {
        resync.setEnabled(model.isAttached());
        if (!model.isAttached()) {
            footer.setForeground(UiPalette.muted());
            footer.setText("No session event log is attached.");
            return;
        }
        if (model.hasGap()) {
            footer.setForeground(UiPalette.ATTENTION);
            footer.setText(model.missingEvents()
                    + " event" + (model.missingEvents() == 1 ? " is" : "s are")
                    + " no longer retained by the engine; Resync reloads what remains.");
        } else if (model.trimmedEvents() > 0) {
            footer.setForeground(UiPalette.muted());
            footer.setText(model.trimmedEvents()
                    + " older row" + (model.trimmedEvents() == 1 ? "" : "s")
                    + " trimmed from this panel; the engine log is still the source.");
        } else if (model.resyncs() > 0) {
            footer.setForeground(UiPalette.muted());
            footer.setText("Resynced " + model.resyncs() + " time"
                    + (model.resyncs() == 1 ? "" : "s")
                    + "; cursor at #" + model.cursor() + ".");
        } else {
            footer.setForeground(UiPalette.muted());
            footer.setText("Following live appends after cursor #" + model.cursor() + ".");
        }
    }

    private void showDetail() {
        EventLogModel.Row row = list.getSelectedValue();
        if (row == null) {
            detail.setText(rows.isEmpty()
                    ? (filter.getText().trim().isEmpty()
                    ? "No session events recorded yet."
                    : "No event matches this filter.")
                    : "Select an event to read its full payload.");
            detail.setCaretPosition(0);
            return;
        }
        detail.setText(EventLogText.detail(row));
        detail.setCaretPosition(0);
    }

    /** Select one retained event by its engine sequence number. */
    public boolean selectEvent(long seq) {
        int found = indexOf(seq);
        if (found < 0) {
            return false;
        }
        list.setSelectedIndex(found);
        java.awt.Rectangle bounds = list.getCellBounds(found, found);
        if (bounds != null) {
            list.ensureIndexIsVisible(found);
        }
        showDetail();
        return true;
    }

    public long selectedEventSequence() {
        EventLogModel.Row row = list.getSelectedValue();
        return row == null ? -1 : row.seq();
    }

    /** Reload retained events from the engine, same action as the Resync button. */
    public void resync() {
        model.resync();
    }

    /** Summary label text, exposed for headless assertions and gate logs. */
    public String summaryText() {
        return summary.getText();
    }

    /** Footer/status text, exposed for headless assertions and gate logs. */
    public String footerText() {
        return footer.getText();
    }

    /** Selected event detail text, exposed for headless assertions and gate logs. */
    public String detailText() {
        return detail.getText();
    }

    /** Number of rows currently visible after the filter. */
    public int visibleRowCount() {
        return rows.size();
    }

    public void dispose() {
        model.removeListener(this);
    }

    private static final class RowRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                      boolean selected, boolean focus) {
            EventLogModel.Row row = (EventLogModel.Row) value;
            JLabel label = (JLabel) super.getListCellRendererComponent(
                    list, EventLogText.rowLabel(row), index, selected, focus);
            UiFonts.applyMono(label, UiFonts.BODY, Font.PLAIN);
            return label;
        }
    }
}
