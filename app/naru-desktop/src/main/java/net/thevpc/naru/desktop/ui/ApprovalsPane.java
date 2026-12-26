package net.thevpc.naru.desktop.ui;

import net.thevpc.naru.api.access.NaruApprovalTicket;
import net.thevpc.naru.desktop.model.ApprovalsModel;
import net.thevpc.naru.desktop.model.NaruSessionModel;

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
import javax.swing.ListSelectionModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Font;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The human-in-the-loop approvals section inside the desktop Permissions tab.
 *
 * <p>It projects the session's {@link NaruApprovalBroker} queue: pending ASK
 * tickets appear first, selecting one shows the exact actor/action/resource/rule,
 * and Approve once, Approve always, or Deny writes the decision through the same
 * broker the console's {@code /approval} directive uses. After an approval the
 * model's next retry consumes the one-shot allowance (or the installed
 * session-scoped ALLOW rule), so both hosts remain the same policy boundary.
 */
public final class ApprovalsPane extends JPanel implements ApprovalsModel.Listener {

    private final NaruSessionModel session;
    private final ApprovalsModel model;
    private final DefaultListModel<NaruApprovalTicket> rows = new DefaultListModel<>();
    private final JList<NaruApprovalTicket> list = new JList<>(rows);
    private final JTextArea detail = TextAreas.readOnly();
    private final JLabel pendingLabel = new JLabel(" ");
    private final JLabel note = new JLabel(" ");
    private final JButton approveOnce = new JButton("Approve once");
    private final JButton approveAlways = new JButton("Approve always");
    private final JButton deny = new JButton("Deny");

    public ApprovalsPane(NaruSessionModel session) {
        super(new BorderLayout());
        this.session = session;
        this.model = session.approvals();

        pendingLabel.setBorder(BorderFactory.createEmptyBorder(4, 6, 2, 6));
        UiFonts.apply(pendingLabel, UiFonts.SECONDARY, Font.BOLD);
        pendingLabel.getAccessibleContext().setAccessibleName("Approvals summary");
        approveOnce.setToolTipText("Allow the next retry of this exact action once");
        approveAlways.setToolTipText("Approve this action and install a session rule for it");
        deny.setToolTipText("Refuse this request; the agent stays blocked on it");
        approveOnce.getAccessibleContext().setAccessibleName("Approve once");
        approveAlways.getAccessibleContext().setAccessibleName("Approve always");
        deny.getAccessibleContext().setAccessibleName("Deny approval");

        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        bar.add(pendingLabel);
        bar.add(approveOnce);
        bar.add(approveAlways);
        bar.add(deny);

        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new RowRenderer());
        UiFonts.applyMono(list, UiFonts.BODY, Font.PLAIN);
        list.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                showDetail();
            }
        });

        JSplitPane split = SplitPanes.vertical(new JScrollPane(list), new JScrollPane(detail));
        split.setResizeWeight(0.45);
        split.setDividerLocation(0.45);
        detail.setMinimumSize(new java.awt.Dimension(0, 24));

        note.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
        UiFonts.apply(note, UiFonts.CAPTION, Font.PLAIN);
        note.setForeground(UiPalette.muted());
        note.getAccessibleContext().setAccessibleName("Approval note");

        approveOnce.addActionListener(e -> decide(true, false));
        approveAlways.addActionListener(e -> decide(true, true));
        deny.addActionListener(e -> decide(false, false));

        add(bar, BorderLayout.NORTH);
        add(split, BorderLayout.CENTER);
        add(note, BorderLayout.SOUTH);

        model.addListener(this);
        approvalsChanged();
    }

    @Override
    public void approvalsChanged() {
        String selected = selectedTicketId();
        List<NaruApprovalTicket> next = new ArrayList<>(model.tickets());
        // pending calls first; the stable sort keeps broker insertion order inside each group
        next.sort(Comparator.comparingInt(t ->
                t.status() == NaruApprovalTicket.Status.PENDING ? 0 : 1));
        rows.clear();
        for (NaruApprovalTicket t : next) {
            rows.addElement(t);
        }
        if (selected != null) {
            selectTicket(selected);
        }
        int pending = model.pending().size();
        pendingLabel.setText(!model.isAttached()
                ? "Approvals unavailable"
                : pending == 0
                ? "No pending approvals"
                : pending + " pending approval" + (pending == 1 ? "" : "s"));
        if (!model.isAttached()) {
            note.setText("the approvals extension is not installed in this session");
        } else if (pending > 0) {
            note.setText("Select a pending request, then approve once/always or deny.");
        } else if (!model.tickets().isEmpty()) {
            note.setText("No pending approvals. Decided requests remain visible below.");
        } else {
            note.setText("No approval requests yet. An ASK permission rule creates one.");
        }
        updateButtons();
        if (list.getSelectedIndex() < 0) {
            showDetail();
        }
    }

    /** Select a ticket by id. Returns false when it is no longer in the queue. */
    public boolean selectTicket(String id) {
        if (id == null) {
            return false;
        }
        for (int i = 0; i < rows.size(); i++) {
            if (id.equals(rows.get(i).id())) {
                list.setSelectedIndex(i);
                java.awt.Rectangle r = list.getCellBounds(i, i);
                if (r != null) {
                    list.ensureIndexIsVisible(i);
                }
                showDetail();
                return true;
            }
        }
        return false;
    }

    public String selectedTicketId() {
        NaruApprovalTicket t = list.getSelectedValue();
        return t == null ? null : t.id();
    }

    /** The status/result line text, exposed for headless assertions. */
    public String noteText() {
        return note.getText();
    }

    /** Summary label text, exposed for headless assertions. */
    public String pendingText() {
        return pendingLabel.getText();
    }

    /** Approve the selected pending ticket once or always, for tests and host actions. */
    public void approveSelected(boolean always) {
        decide(true, always);
    }

    /** Deny the selected pending ticket, for tests and host actions. */
    public void denySelected() {
        decide(false, false);
    }

    public void dispose() {
        model.removeListener(this);
    }

    private void decide(boolean approve, boolean always) {
        NaruApprovalTicket t = list.getSelectedValue();
        if (t == null) {
            return;
        }
        String id = t.id();
        String error = approve ? model.approve(id, always) : model.deny(id);
        if (error != null) {
            note.setForeground(UiPalette.ATTENTION);
            note.setText(error);
            return;
        }
        note.setForeground(UiPalette.muted());
        if (!approve) {
            note.setText("approval " + id + " denied");
        } else if (always) {
            note.setText("approval " + id + " approved always (a session ALLOW rule was installed)");
        } else {
            note.setText("approval " + id + " approved once (retry the action)");
        }
    }

    private void updateButtons() {
        NaruApprovalTicket t = list.getSelectedValue();
        boolean pending = t != null && t.status() == NaruApprovalTicket.Status.PENDING
                && model.isAttached();
        approveOnce.setEnabled(pending);
        approveAlways.setEnabled(pending);
        deny.setEnabled(pending);
    }

    private void showDetail() {
        NaruApprovalTicket t = list.getSelectedValue();
        if (t == null) {
            detail.setText(rows.isEmpty()
                    ? (model.isAttached()
                    ? "No approval requests. Pending ASK decisions will appear here."
                    : "The approvals extension is not installed in this session.")
                    : "Select an approval request to see its details.");
            detail.setCaretPosition(0);
            updateButtons();
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("id          ").append(t.id()).append('\n');
        sb.append("status      ").append(t.status()).append('\n');
        sb.append("task        ").append(t.taskId() < 0 ? "(session)" : "#" + t.taskId()).append('\n');
        sb.append("action      ").append(t.action() == null ? "?" : t.action().id()).append('\n');
        sb.append("resource    ").append(t.resourceType() == null ? "?" : t.resourceType().id())
                .append(' ').append(t.locator() == null ? "" : t.locator()).append('\n');
        sb.append("actor       ").append(t.actor() == null ? "(unknown)" : t.actor().toString()).append('\n');
        if (t.ruleId() != null && !t.ruleId().isBlank()) {
            sb.append("rule        ").append(t.ruleId()).append('\n');
        }
        if (t.reason() != null && !t.reason().isBlank()) {
            sb.append("reason      ").append(t.reason()).append('\n');
        }
        sb.append("requested   ").append(t.createdAt() == null ? "?" : t.createdAt()).append('\n');
        if (t.decidedAt() != null) {
            sb.append("decided     ").append(t.decidedAt()).append('\n');
        }
        if (t.status() == NaruApprovalTicket.Status.PENDING) {
            sb.append("\nApprove once allows the next retry only; Approve always installs a "
                    + "session-scoped ALLOW rule; Deny leaves the action blocked.");
        }
        detail.setText(sb.toString());
        detail.setCaretPosition(0);
        updateButtons();
    }

    private static final class RowRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(JList<?> l, Object value, int index,
                                                      boolean selected, boolean focus) {
            NaruApprovalTicket t = (NaruApprovalTicket) value;
            String text = t.id() + "  [" + t.status() + "]  "
                    + (t.action() == null ? "?" : t.action().id()) + " "
                    + (t.resourceType() == null ? "?" : t.resourceType().id()) + " "
                    + (t.locator() == null ? "" : t.locator());
            JLabel label = (JLabel) super.getListCellRendererComponent(l, text, index, selected, focus);
            UiFonts.applyMono(label, UiFonts.BODY, t.status() == NaruApprovalTicket.Status.PENDING
                    ? Font.BOLD : Font.PLAIN);
            return label;
        }
    }
}
