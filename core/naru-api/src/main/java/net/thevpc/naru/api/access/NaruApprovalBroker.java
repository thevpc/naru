package net.thevpc.naru.api.access;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.registry.NaruSessionExtension;
import net.thevpc.naru.api.task.NaruTask;

import java.util.List;

/**
 * The session extension that turns an {@link NaruAccessEffect#ASK} decision into a
 * durable ticket an operator can approve or deny.
 */
public interface NaruApprovalBroker extends NaruSessionExtension {
    String NAME = "approvals";

    NaruApprovalTicket request(NaruTask task, NaruResource resource,
                               NaruAction action, NaruAccessDecision decision);

    List<NaruApprovalTicket> tickets();

    List<NaruApprovalTicket> pending();

    NaruApprovalTicket decide(String ticketId, boolean approve, boolean always);

    boolean consumeAllowance(NaruTask task, NaruResource resource, NaruAction action);

    /**
     * The approval broker installed on {@code session}, or {@code null} when the
     * optional permissions extension is not present. Mirrors
     * {@link NaruPermissionStore#of(net.thevpc.naru.api.agent.NaruSession)} so a
     * library host can decide approvals without knowing the extension class.
     */
    static NaruApprovalBroker of(NaruSession session) {
        if (session == null || session.registry() == null) {
            return null;
        }
        try {
            return session.registry().extension(NAME, NaruApprovalBroker.class).orNull();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
