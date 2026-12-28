package net.thevpc.naru.desktop.model;

import net.thevpc.naru.api.access.NaruApprovalBroker;
import net.thevpc.naru.api.access.NaruApprovalTicket;
import net.thevpc.naru.desktop.util.EDT;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The view-model behind the Approvals section of the Permissions tab. EDT-confined and
 * Swing-free, like {@link PermissionsModel}.
 *
 * <p>It owns no approval state of its own: tickets and decisions belong to the session's
 * {@link NaruApprovalBroker} extension, and this class only projects the broker's queue
 * so a desktop host can list pending requests and approve/deny them without resolving
 * extension implementation classes. A profile without the approvals extension attaches
 * null and the pane says so.
 */
public final class ApprovalsModel {

    public interface Listener {
        void approvalsChanged();
    }

    private final List<Listener> listeners = new ArrayList<>();
    private NaruApprovalBroker broker;
    private List<NaruApprovalTicket> tickets = List.of();

    /**
     * Bind to the session's approval broker, or null when the extension is not installed.
     * Called on the EDT once the session exists.
     */
    public void attach(NaruApprovalBroker broker) {
        EDT.check("ApprovalsModel.attach");
        if (this.broker == broker) {
            refresh();
            return;
        }
        boolean wasAttached = this.broker != null;
        this.broker = broker;
        boolean ticketsChanged = refresh();
        if (!ticketsChanged && wasAttached != (broker != null)) {
            // A freshly attached broker with no tickets yet still changes "unavailable" into
            // "no pending approvals". refresh() only fires on a ticket-list change, so the
            // attach/detach edge has to notify the pane itself.
            fire();
        }
    }

    public void detach() {
        EDT.check("ApprovalsModel.detach");
        boolean wasAttached = broker != null;
        broker = null;
        boolean hadTickets = !tickets.isEmpty();
        tickets = List.of();
        if (wasAttached || hadTickets) {
            fire();
        }
    }

    public boolean isAttached() {
        return broker != null;
    }

    public List<NaruApprovalTicket> tickets() {
        return tickets;
    }

    public List<NaruApprovalTicket> pending() {
        List<NaruApprovalTicket> out = new ArrayList<>();
        for (NaruApprovalTicket t : tickets) {
            if (t.status() == NaruApprovalTicket.Status.PENDING) {
                out.add(t);
            }
        }
        return out;
    }

    public NaruApprovalTicket ticket(String id) {
        if (id == null) {
            return null;
        }
        for (NaruApprovalTicket t : tickets) {
            if (id.equals(t.id())) {
                return t;
            }
        }
        return null;
    }

    /**
     * Re-read the broker's tickets. Returns true when the projection changed; listeners
     * fire on a change in either case.
     */
    public boolean refresh() {
        EDT.check("ApprovalsModel.refresh");
        List<NaruApprovalTicket> next;
        NaruApprovalBroker b = broker;
        if (b == null) {
            next = List.of();
        } else {
            try {
                List<NaruApprovalTicket> read = b.tickets();
                next = read == null ? List.of() : List.copyOf(read);
            } catch (RuntimeException e) {
                next = List.of();
            }
        }
        if (same(tickets, next)) {
            return false;
        }
        tickets = next;
        fire();
        return true;
    }

    /**
     * Approve one pending ticket, once or always. Returns null on success, otherwise the
     * reason the broker refused the decision.
     */
    public String approve(String ticketId, boolean always) {
        return decide(ticketId, true, always);
    }

    /** Deny one pending ticket. Returns null on success, otherwise the reason. */
    public String deny(String ticketId) {
        return decide(ticketId, false, false);
    }

    private String decide(String ticketId, boolean approve, boolean always) {
        EDT.check("ApprovalsModel.decide");
        NaruApprovalBroker b = broker;
        if (b == null) {
            return "the approvals extension is not installed";
        }
        try {
            b.decide(ticketId, approve, always);
        } catch (RuntimeException e) {
            return e.getMessage() == null ? String.valueOf(e) : e.getMessage();
        }
        refresh();
        return null;
    }

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) {
            listeners.add(l);
        }
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void fire() {
        for (Listener l : new ArrayList<>(listeners)) {
            l.approvalsChanged();
        }
    }

    private static boolean same(List<NaruApprovalTicket> a, List<NaruApprovalTicket> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            NaruApprovalTicket x = a.get(i);
            NaruApprovalTicket y = b.get(i);
            if (!Objects.equals(x.id(), y.id())
                    || x.status() != y.status()
                    || !Objects.equals(x.decidedAt(), y.decidedAt())
                    || !Objects.equals(x.taskId(), y.taskId())
                    || x.resourceType() != y.resourceType()
                    || !Objects.equals(x.locator(), y.locator())
                    || x.action() != y.action()) {
                return false;
            }
        }
        return true;
    }
}
