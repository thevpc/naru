package net.thevpc.naru.desktop.ui;

import net.thevpc.naru.api.store.NaruRestoreResult;
import net.thevpc.naru.api.store.NaruSessionVersionStore;
import net.thevpc.naru.api.store.NaruVersionRef;
import net.thevpc.naru.desktop.model.NaruSessionModel;
import net.thevpc.naru.desktop.model.VersionsModel;
import net.thevpc.naru.desktop.util.EDT;
import net.thevpc.naru.desktop.util.VersionText;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Font;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * The session History tab: committed versions newest first, a task-level diff against another
 * version, and the controls to commit, label, restore, or clean versions.
 *
 * <p>All reads/writes go through {@link VersionsModel}; the pane never reaches into the session.
 * The engine operations are blocking, so buttons run them on a SwingWorker and refresh the model
 * back on the EDT. Diff loading is generation-guarded so selecting another row cannot let an older
 * comparison overwrite the newer selection.
 */
public final class VersionPane extends JPanel implements VersionsModel.Listener {

    private final VersionsModel model;
    private final DefaultListModel<NaruVersionRef> rows = new DefaultListModel<>();
    private final JList<NaruVersionRef> list = new JList<>(rows);
    private final JComboBox<NaruVersionRef> compareTo = new JComboBox<>();
    private final JTextArea detail = TextAreas.readOnly();
    private final JLabel summary = new JLabel(" ");
    private final JLabel note = new JLabel(" ");
    private final JButton commit = new JButton("Commit…");
    private final JButton label = new JButton("Label…");
    private final JButton restore = new JButton("Restore");
    private final JButton gc = new JButton("Clean…");
    private boolean reloading;
    private boolean busy;
    private boolean hadVersions;
    private long diffGeneration;

    public VersionPane(NaruSessionModel session) {
        super(new BorderLayout());
        this.model = session.versions();
        buildUi();
        model.addListener(this);
        versionsChanged();
    }

    private void buildUi() {
        summary.setBorder(BorderFactory.createEmptyBorder(4, 6, 2, 6));
        UiFonts.apply(summary, UiFonts.SECONDARY, Font.BOLD);
        summary.setForeground(UiPalette.muted());
        summary.getAccessibleContext().setAccessibleName("Version history summary");

        commit.setToolTipText("Save the current session state as a restore point");
        label.setToolTipText("Give the selected version a human name");
        restore.setToolTipText("Replace the live session with the selected version");
        gc.setToolTipText("Remove versions outside the default retention policy");
        commit.getAccessibleContext().setAccessibleName("Commit version");
        label.getAccessibleContext().setAccessibleName("Label version");
        restore.getAccessibleContext().setAccessibleName("Restore version");
        gc.getAccessibleContext().setAccessibleName("Clean versions");
        commit.addActionListener(e -> commitDialog());
        label.addActionListener(e -> labelDialog());
        restore.addActionListener(e -> restoreDialog());
        gc.addActionListener(e -> gcDialog());

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        actions.add(commit);
        actions.add(label);
        actions.add(restore);
        actions.add(gc);

        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new VersionRenderer());
        UiFonts.applyMono(list, UiFonts.BODY, Font.PLAIN);
        list.addListSelectionListener(e -> {
            if (!reloading && !e.getValueIsAdjusting()) {
                ensureCompareTarget();
                loadDiff();
            }
        });

        compareTo.setRenderer(new CompareRenderer());
        compareTo.setFocusable(false);
        compareTo.setToolTipText("Show the task-level difference between the selected version and this one");
        compareTo.addActionListener(e -> {
            if (!reloading) {
                loadDiff();
            }
        });
        JPanel compareRow = new JPanel(new BorderLayout(6, 0));
        compareRow.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
        compareRow.add(new JLabel("Compare to"), BorderLayout.WEST);
        compareRow.add(compareTo, BorderLayout.CENTER);

        JPanel detailPanel = new JPanel(new BorderLayout());
        detailPanel.add(compareRow, BorderLayout.NORTH);
        detailPanel.add(new JScrollPane(detail), BorderLayout.CENTER);

        JSplitPane split = SplitPanes.vertical(new JScrollPane(list), detailPanel);
        split.setResizeWeight(0.42);
        split.setDividerLocation(0.42);
        detail.setMinimumSize(new java.awt.Dimension(0, 24));

        note.setBorder(BorderFactory.createEmptyBorder(2, 6, 3, 6));
        UiFonts.apply(note, UiFonts.CAPTION, Font.PLAIN);
        note.setForeground(UiPalette.muted());
        note.getAccessibleContext().setAccessibleName("Version history status");

        JPanel head = new JPanel(new BorderLayout());
        head.add(summary, BorderLayout.NORTH);
        head.add(actions, BorderLayout.SOUTH);

        add(head, BorderLayout.NORTH);
        add(split, BorderLayout.CENTER);
        add(note, BorderLayout.SOUTH);
    }

    // ── model listener ───────────────────────────────────────────────────────

    @Override
    public void versionsChanged() {
        EDT.check("VersionPane.versionsChanged");
        refreshList();
        boolean nowEmpty = rows.isEmpty();
        if (!model.isAttached()) {
            setNote("No session attached.", UiPalette.muted());
        } else if (nowEmpty) {
            setNote("No committed versions yet. Commit one to create a restore point.", UiPalette.muted());
        } else if (!hadVersions) {
            setNote("Select a version to inspect it or compare it with another.", UiPalette.muted());
        }
        hadVersions = !nowEmpty;
    }

    private void refreshList() {
        Long selectedSeq = selectedVersionSequenceOrNull();
        Long compareSeq = compareSequenceOrNull();
        List<NaruVersionRef> versions = model.versions();
        reloading = true;
        try {
            rows.clear();
            for (NaruVersionRef version : versions) {
                rows.addElement(version);
            }
            if (selectedSeq != null) {
                selectRowSilently(selectedSeq);
            }
            if (list.getSelectedIndex() < 0 && !rows.isEmpty()) {
                list.setSelectedIndex(0);
                list.ensureIndexIsVisible(0);
            }
            compareTo.removeAllItems();
            for (NaruVersionRef version : versions) {
                compareTo.addItem(version);
            }
            NaruVersionRef desired = compareSeq == null ? null : findIn(versions, compareSeq);
            if (desired == null) {
                desired = defaultCompareTarget(list.getSelectedValue(), versions);
            }
            selectCompareSilently(desired);
            compareTo.setEnabled(model.isAttached() && !versions.isEmpty());
        } finally {
            reloading = false;
        }
        summary.setText(VersionText.summary(versions, model.head()));
        updateButtons();
        loadDiff();
    }

    private static NaruVersionRef findIn(List<NaruVersionRef> versions, long seq) {
        for (NaruVersionRef version : versions) {
            if (version.seq() == seq) {
                return version;
            }
        }
        return null;
    }

    private NaruVersionRef defaultCompareTarget(NaruVersionRef selected, List<NaruVersionRef> versions) {
        if (versions.isEmpty()) {
            return null;
        }
        if (selected != null && !selected.isHead()) {
            NaruVersionRef head = model.head();
            if (head != null) {
                return head;
            }
            return versions.get(0);
        }
        if (selected != null && selected.isHead() && versions.size() > 1) {
            return versions.get(1);
        }
        return selected != null ? selected : versions.get(0);
    }

    /** When the selected version becomes the compare target, switch to its default other side. */
    private void ensureCompareTarget() {
        NaruVersionRef selected = list.getSelectedValue();
        NaruVersionRef compare = (NaruVersionRef) compareTo.getSelectedItem();
        if (selected == null) {
            return;
        }
        if (compare == null || compare.seq() == selected.seq()) {
            NaruVersionRef target = defaultCompareTarget(selected, model.versions());
            reloading = true;
            try {
                selectCompareSilently(target);
            } finally {
                reloading = false;
            }
        }
    }

    private void selectCompareSilently(NaruVersionRef target) {
        if (target == null) {
            return;
        }
        for (int i = 0; i < compareTo.getItemCount(); i++) {
            NaruVersionRef item = compareTo.getItemAt(i);
            if (item != null && item.seq() == target.seq()) {
                compareTo.setSelectedIndex(i);
                return;
            }
        }
    }

    private void updateButtons() {
        boolean attached = model.isAttached();
        commit.setEnabled(attached && !busy);
        label.setEnabled(attached && !busy && list.getSelectedValue() != null);
        restore.setEnabled(attached && !busy && list.getSelectedValue() != null);
        gc.setEnabled(attached && !busy);
    }

    // ── diff ─────────────────────────────────────────────────────────────────

    private void loadDiff() {
        NaruVersionRef selected = list.getSelectedValue();
        NaruVersionRef compare = (NaruVersionRef) compareTo.getSelectedItem();
        long generation = ++diffGeneration;
        if (selected == null) {
            detail.setText(VersionText.detail(null, null, null, null));
            detail.setCaretPosition(0);
            return;
        }
        if (compare == null || compare.seq() == selected.seq()) {
            detail.setText(VersionText.detail(selected, null, null, null));
            detail.setCaretPosition(0);
            return;
        }
        detail.setText(VersionText.detail(selected, compare, null, null));
        detail.setCaretPosition(0);
        new SwingWorker<NaruRestoreResult.Diff, Void>() {
            @Override
            protected NaruRestoreResult.Diff doInBackground() {
                return model.diff(String.valueOf(selected.seq()), String.valueOf(compare.seq()));
            }

            @Override
            protected void done() {
                if (generation != diffGeneration) {
                    return;
                }
                try {
                    detail.setText(VersionText.detail(selected, compare, get(), null));
                } catch (Exception ex) {
                    detail.setText(VersionText.detail(selected, compare, null, messageOf(ex)));
                }
                detail.setCaretPosition(0);
            }
        }.execute();
    }

    // ── public actions (dialogs and harness/tests) ───────────────────────────

    public void commitVersion(String reason, String labelText) {
        EDT.check("VersionPane.commitVersion");
        runAction("Commit", () -> {
            NaruVersionRef version = model.commit(reason, labelText);
            return new ActionOutcome("Committed #" + version.seq()
                    + (version.label() == null || version.label().isBlank() ? "" : " · " + version.label()),
                    version.seq());
        });
    }

    public void labelSelected(String labelText) {
        EDT.check("VersionPane.labelSelected");
        NaruVersionRef selected = list.getSelectedValue();
        if (selected == null) {
            setNote("Select a version to label.", UiPalette.ATTENTION);
            return;
        }
        if (labelText == null || labelText.isBlank()) {
            setNote("A label must not be blank.", UiPalette.ATTENTION);
            return;
        }
        runAction("Label", () -> {
            NaruVersionRef version = model.label(String.valueOf(selected.seq()), labelText.trim());
            return new ActionOutcome("Labeled #" + version.seq() + " as " + version.label(), version.seq());
        });
    }

    public void restoreSelected() {
        EDT.check("VersionPane.restoreSelected");
        NaruVersionRef selected = list.getSelectedValue();
        if (selected == null) {
            setNote("Select a version to restore.", UiPalette.ATTENTION);
            return;
        }
        runAction("Restore", () -> {
            NaruRestoreResult result = model.restore(String.valueOf(selected.seq()));
            return new ActionOutcome(VersionText.restoreOutcome(result), selected.seq());
        });
    }

    public void gcVersions() {
        EDT.check("VersionPane.gcVersions");
        runAction("Clean", () -> {
            NaruSessionVersionStore.NaruGcResult result = model.gc();
            return new ActionOutcome(VersionText.gcOutcome(result), null);
        });
    }

    private record ActionOutcome(String message, Long selectedSeq) {
    }

    private void runAction(String title, Callable<ActionOutcome> action) {
        if (busy) {
            return;
        }
        busy = true;
        updateButtons();
        setNote(title + "…", UiPalette.muted());
        new SwingWorker<ActionOutcome, Void>() {
            @Override
            protected ActionOutcome doInBackground() throws Exception {
                return action.call();
            }

            @Override
            protected void done() {
                ActionOutcome outcome = null;
                Throwable failure = null;
                try {
                    outcome = get();
                } catch (Exception ex) {
                    failure = ex.getCause() == null ? ex : ex.getCause();
                }
                busy = false;
                if (failure != null) {
                    updateButtons();
                    setNote(title + " failed: " + messageOf(failure), UiPalette.ATTENTION);
                    return;
                }
                model.refresh();
                if (outcome != null && outcome.selectedSeq() != null) {
                    selectVersion(outcome.selectedSeq());
                }
                updateButtons();
                if (outcome != null) {
                    setNote(outcome.message(), UiPalette.muted());
                }
            }
        }.execute();
    }

    // ── dialogs ──────────────────────────────────────────────────────────────

    private void commitDialog() {
        JTextField reason = new JTextField(24);
        JTextField labelField = new JTextField(24);
        reason.putClientProperty("JTextField.placeholderText", "why this restore point exists (optional)");
        labelField.putClientProperty("JTextField.placeholderText", "name, e.g. before-refactor (optional)");
        JPanel fields = new JPanel();
        fields.setLayout(new javax.swing.BoxLayout(fields, javax.swing.BoxLayout.Y_AXIS));
        fields.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        fields.add(new JLabel("Reason"));
        fields.add(reason);
        fields.add(javax.swing.Box.createVerticalStrut(8));
        fields.add(new JLabel("Label"));
        fields.add(labelField);
        if (DesktopDialog.confirmComponent(SwingUtilities.getWindowAncestor(this), "Commit version", fields)) {
            commitVersion(reason.getText(), labelField.getText());
        }
    }

    private void labelDialog() {
        NaruVersionRef selected = list.getSelectedValue();
        if (selected == null) {
            return;
        }
        String value = DesktopDialog.promptText(SwingUtilities.getWindowAncestor(this), "Label version",
                "Label for #" + selected.seq(), selected.label() == null ? "" : selected.label());
        if (value != null) {
            labelSelected(value);
        }
    }

    private void restoreDialog() {
        NaruVersionRef selected = list.getSelectedValue();
        if (selected == null) {
            return;
        }
        boolean yes = DesktopDialog.confirm(SwingUtilities.getWindowAncestor(this), "Restore version",
                "Replace the live session with version #" + selected.seq()
                        + (selected.label() == null || selected.label().isBlank() ? "" : " (" + selected.label() + ")")
                        + "? Unsaved work after the last save is discarded. The committed history stays.",
                "Restore");
        if (yes) {
            restoreSelected();
        }
    }

    private void gcDialog() {
        boolean yes = DesktopDialog.confirm(SwingUtilities.getWindowAncestor(this), "Clean versions",
                "Remove versions outside the default retention policy (HEAD, the last 50, and recent labels)?",
                "Clean");
        if (yes) {
            gcVersions();
        }
    }

    // ── reads / selection for tests and harness ──────────────────────────────

    public boolean selectVersion(long seq) {
        EDT.check("VersionPane.selectVersion");
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).seq() == seq) {
                list.setSelectedIndex(i);
                java.awt.Rectangle bounds = list.getCellBounds(i, i);
                if (bounds != null) {
                    list.ensureIndexIsVisible(i);
                }
                ensureCompareTarget();
                loadDiff();
                return true;
            }
        }
        return false;
    }

    private boolean selectRowSilently(long seq) {
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).seq() == seq) {
                list.setSelectedIndex(i);
                java.awt.Rectangle bounds = list.getCellBounds(i, i);
                if (bounds != null) {
                    list.ensureIndexIsVisible(i);
                }
                return true;
            }
        }
        return false;
    }

    public long selectedVersionSequence() {
        NaruVersionRef selected = list.getSelectedValue();
        return selected == null ? -1 : selected.seq();
    }

    private Long selectedVersionSequenceOrNull() {
        long seq = selectedVersionSequence();
        return seq < 0 ? null : seq;
    }

    private Long compareSequenceOrNull() {
        NaruVersionRef compare = (NaruVersionRef) compareTo.getSelectedItem();
        return compare == null ? null : compare.seq();
    }

    public int versionCount() {
        return rows.size();
    }

    public String summaryText() {
        return summary.getText();
    }

    public String detailText() {
        return detail.getText();
    }

    public String noteText() {
        return note.getText();
    }

    public boolean isBusy() {
        return busy;
    }

    public void refreshVersions() {
        EDT.check("VersionPane.refreshVersions");
        model.refresh();
    }

    private void setNote(String text, java.awt.Color color) {
        note.setForeground(color);
        note.setText(text == null ? "" : text);
    }

    private static String messageOf(Throwable error) {
        if (error == null) {
            return "";
        }
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    public void dispose() {
        diffGeneration++;
        model.removeListener(this);
    }

    private static final class VersionRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                      boolean selected, boolean focus) {
            NaruVersionRef version = (NaruVersionRef) value;
            JLabel cell = (JLabel) super.getListCellRendererComponent(
                    list, VersionText.rowLabel(version), index, selected, focus);
            UiFonts.applyMono(cell, UiFonts.BODY, version != null && version.isHead() ? Font.BOLD : Font.PLAIN);
            return cell;
        }
    }

    private static final class CompareRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                      boolean selected, boolean focus) {
            NaruVersionRef version = (NaruVersionRef) value;
            JLabel cell = (JLabel) super.getListCellRendererComponent(
                    list, VersionText.compareName(version), index, selected, focus);
            UiFonts.applyMono(cell, UiFonts.SECONDARY, Font.PLAIN);
            return cell;
        }
    }
}
