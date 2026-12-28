package net.thevpc.naru.desktop.ui;

import net.thevpc.naru.api.access.NaruAccessDecision;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruActor;
import net.thevpc.naru.api.access.NaruApprovalBroker;
import net.thevpc.naru.api.access.NaruApprovalTicket;
import net.thevpc.naru.api.access.NaruResource;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.desktop.host.InteractionHost;
import net.thevpc.naru.desktop.support.TestHosts;
import net.thevpc.naru.desktop.model.NaruSessionModel;
import net.thevpc.naru.desktop.util.EDT;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.GraphicsEnvironment;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Approvals section as an object, built off-screen: pending requests are visible, selecting
 * one shows the exact actor/action/resource, and the buttons decide through the broker seam the
 * console /approval directive uses.
 */
class ApprovalsPaneTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    private static void onEdt(ThrowingRunnable body) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try {
                body.run();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static NaruSessionModel unbootedSession() {
        return new NaruSessionModel(() -> {
            throw new IllegalStateException("this test never starts a workspace");
        }, NPath.of(System.getProperty("java.io.tmpdir")), TestHosts.newHost());
    }

    private static NaruApprovalTicket ticket(String id) {
        return new NaruApprovalTicket(id, 7L, NaruResourceType.TOOL, "run_shell",
                NaruAction.CALL, NaruActor.agent("worker", null), "ask-shell",
                "require approval to call tool run_shell", NaruApprovalTicket.Status.PENDING,
                Instant.parse("2026-12-26T10:00:00Z"), null);
    }

    @Test
    void pendingTicketCanBeApprovedOnceAndSelectionSurvivesRefresh() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(GraphicsEnvironment.isHeadless());
        EDT.setStrict(true);
        try {
            FakeBroker broker = new FakeBroker();
            broker.tickets.put("apr-1", ticket("apr-1"));
            onEdt(() -> {
                NaruSessionModel session = unbootedSession();
                session.approvals().attach(broker);
                ApprovalsPane pane = new ApprovalsPane(session);
                assertTrue(pane.pendingText().contains("1 pending approval"), pane.pendingText());
                assertFalse(pane.selectedTicketId() != null, "nothing selected before the user chooses");
                assertTrue(pane.selectTicket("apr-1"));
                assertEquals("apr-1", pane.selectedTicketId());
                assertFalse(pane.selectTicket("no-such-ticket"));

                pane.approveSelected(false);
                assertEquals(NaruApprovalTicket.Status.APPROVED_ONCE,
                        broker.tickets.get("apr-1").status());
                assertTrue(pane.noteText().contains("approved once"), pane.noteText());
                assertTrue(pane.pendingText().contains("No pending"), pane.pendingText());
                assertEquals("apr-1", pane.selectedTicketId(),
                        "the decided ticket remains selected so its new status is visible");
                pane.dispose();
                session.approvals().detach();
            });
        } finally {
            EDT.setStrict(false);
        }
    }

    @Test
    void paneBuiltBeforeAttachSwitchesFromUnavailableToReady() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(GraphicsEnvironment.isHeadless());
        EDT.setStrict(true);
        try {
            FakeBroker broker = new FakeBroker();
            onEdt(() -> {
                NaruSessionModel session = unbootedSession();
                ApprovalsPane pane = new ApprovalsPane(session);
                assertTrue(pane.pendingText().contains("unavailable"), pane.pendingText());
                // The window builds the pane before boot attaches the broker; attaching a broker
                // with no tickets yet must still repaint the pane out of "unavailable".
                session.approvals().attach(broker);
                assertTrue(pane.pendingText().contains("No pending approvals"), pane.pendingText());
                assertTrue(pane.noteText().contains("No approval requests"), pane.noteText());
                pane.dispose();
                session.approvals().detach();
            });
        } finally {
            EDT.setStrict(false);
        }
    }

    @Test
    void approvalAlwaysAndDenyAreAvailableAndUninstalledExtensionSaysSo() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(GraphicsEnvironment.isHeadless());
        EDT.setStrict(true);
        try {
            FakeBroker broker = new FakeBroker();
            broker.tickets.put("apr-1", ticket("apr-1"));
            broker.tickets.put("apr-2", ticket("apr-2"));
            onEdt(() -> {
                NaruSessionModel session = unbootedSession();
                session.approvals().attach(broker);
                ApprovalsPane pane = new ApprovalsPane(session);
                assertTrue(pane.selectTicket("apr-1"));
                pane.approveSelected(true);
                assertEquals(NaruApprovalTicket.Status.APPROVED_ALWAYS,
                        broker.tickets.get("apr-1").status());
                assertTrue(pane.noteText().contains("approved always"), pane.noteText());
                assertTrue(pane.selectTicket("apr-2"));
                pane.denySelected();
                assertEquals(NaruApprovalTicket.Status.DENIED, broker.tickets.get("apr-2").status());
                assertTrue(pane.noteText().contains("denied"), pane.noteText());
                pane.dispose();
                session.approvals().detach();

                NaruSessionModel missing = unbootedSession();
                missing.approvals().attach(null);
                ApprovalsPane off = new ApprovalsPane(missing);
                assertTrue(off.pendingText().contains("unavailable"), off.pendingText());
                assertTrue(off.noteText().contains("not installed"), off.noteText());
                off.dispose();
            });
        } finally {
            EDT.setStrict(false);
        }
    }

    private static final class FakeBroker implements NaruApprovalBroker {
        final Map<String, NaruApprovalTicket> tickets = new LinkedHashMap<>();

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public NaruApprovalTicket request(NaruTask task, NaruResource resource,
                                          NaruAction action, NaruAccessDecision decision) {
            NaruApprovalTicket t = ticket("apr-new");
            tickets.put(t.id(), t);
            return t;
        }

        @Override
        public List<NaruApprovalTicket> tickets() {
            return new ArrayList<>(tickets.values());
        }

        @Override
        public List<NaruApprovalTicket> pending() {
            List<NaruApprovalTicket> out = new ArrayList<>();
            for (NaruApprovalTicket t : tickets.values()) {
                if (t.status() == NaruApprovalTicket.Status.PENDING) out.add(t);
            }
            return out;
        }

        @Override
        public NaruApprovalTicket decide(String ticketId, boolean approve, boolean always) {
            NaruApprovalTicket old = tickets.get(ticketId);
            if (old == null) throw new IllegalArgumentException("no such approval ticket '" + ticketId + "'");
            if (old.status() != NaruApprovalTicket.Status.PENDING) {
                throw new IllegalArgumentException("already " + old.status());
            }
            NaruApprovalTicket.Status next = !approve ? NaruApprovalTicket.Status.DENIED
                    : always ? NaruApprovalTicket.Status.APPROVED_ALWAYS
                    : NaruApprovalTicket.Status.APPROVED_ONCE;
            NaruApprovalTicket updated = old.withStatus(next, Instant.now());
            tickets.put(ticketId, updated);
            return updated;
        }

        @Override
        public boolean consumeAllowance(NaruTask task, NaruResource resource, NaruAction action) {
            return false;
        }
    }
}
