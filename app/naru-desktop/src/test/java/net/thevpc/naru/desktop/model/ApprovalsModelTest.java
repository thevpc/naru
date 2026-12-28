package net.thevpc.naru.desktop.model;

import net.thevpc.naru.api.access.NaruAccessDecision;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruActor;
import net.thevpc.naru.api.access.NaruApprovalBroker;
import net.thevpc.naru.api.access.NaruApprovalTicket;
import net.thevpc.naru.api.access.NaruResource;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.desktop.util.EDT;
import net.thevpc.nuts.Nuts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApprovalsModelTest {

    private ApprovalsModel model;
    private FakeBroker broker;

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    @BeforeEach
    void strict() {
        EDT.setStrict(true);
        model = new ApprovalsModel();
        broker = new FakeBroker();
    }

    @AfterEach
    void relaxed() throws Exception {
        onEdt(model::detach);
        EDT.setStrict(false);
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

    private static NaruApprovalTicket ticket(String id) {
        return new NaruApprovalTicket(id, 7L, NaruResourceType.TOOL, "run_shell",
                NaruAction.CALL, NaruActor.agent("worker", null), "ask-shell",
                "require approval to call tool run_shell", NaruApprovalTicket.Status.PENDING,
                Instant.parse("2026-12-26T10:00:00Z"), null);
    }

    @Test
    void projectsPendingTicketsAndAppliesDecisionsThroughTheBroker() throws Exception {
        broker.tickets.put("apr-1", ticket("apr-1"));
        List<String> changes = new ArrayList<>();
        onEdt(() -> {
            model.addListener(() -> changes.add("changed"));
            model.attach(broker);
            assertTrue(model.isAttached());
            assertEquals(1, model.pending().size());
            assertNotNull(model.ticket("apr-1"));
            assertEquals(1, changes.size(), "attach projects the existing queue");

            assertNull(model.approve("apr-1", true), "approve always succeeds");
            assertEquals(List.of("decide:apr-1:true:true"), broker.calls);
            assertEquals(NaruApprovalTicket.Status.APPROVED_ALWAYS,
                    broker.tickets.get("apr-1").status());
            assertTrue(model.pending().isEmpty(), "a decided ticket is no longer pending");
            assertEquals(NaruApprovalTicket.Status.APPROVED_ALWAYS,
                    model.ticket("apr-1").status());
            assertTrue(changes.size() >= 2, "a decision refreshes listeners");

            assertTrue(model.deny("nope") != null, "missing tickets report the broker's reason");
        });
    }

    @Test
    void approveOnceAndDenyGoThroughTheSameSeam() throws Exception {
        broker.tickets.put("apr-1", ticket("apr-1"));
        broker.tickets.put("apr-2", ticket("apr-2"));
        onEdt(() -> {
            model.attach(broker);
            assertNull(model.approve("apr-1", false));
            assertNull(model.deny("apr-2"));
            assertEquals(NaruApprovalTicket.Status.APPROVED_ONCE,
                    broker.tickets.get("apr-1").status());
            assertEquals(NaruApprovalTicket.Status.DENIED,
                    broker.tickets.get("apr-2").status());
            assertTrue(model.pending().isEmpty());
        });
    }

    @Test
    void attachingAnEmptyBrokerStillNotifiesTheAttachmentEdge() throws Exception {
        List<String> changes = new ArrayList<>();
        onEdt(() -> {
            model.addListener(() -> changes.add("changed"));
            model.attach(broker);
            assertTrue(model.isAttached());
            assertEquals(1, changes.size(),
                    "an empty queue still moves the pane from unavailable to no pending approvals");
            model.detach();
            assertFalse(model.isAttached());
            assertEquals(2, changes.size(), "detach also leaves no stale attached state on screen");
        });
    }

    @Test
    void unattachedModelSaysTheExtensionIsMissingAndRefusesDecisions() throws Exception {
        onEdt(() -> {
            model.attach(null);
            assertFalse(model.isAttached());
            assertTrue(model.tickets().isEmpty());
            assertNotNull(model.approve("apr-1", false));
            assertTrue(model.approve("apr-1", false).contains("not installed"));
        });
    }

    private static final class FakeBroker implements NaruApprovalBroker {
        final Map<String, NaruApprovalTicket> tickets = new LinkedHashMap<>();
        final List<String> calls = new ArrayList<>();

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
            calls.add("decide:" + ticketId + ":" + approve + ":" + always);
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
