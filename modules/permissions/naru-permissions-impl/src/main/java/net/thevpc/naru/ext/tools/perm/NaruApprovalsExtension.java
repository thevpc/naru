package net.thevpc.naru.ext.tools.perm;

import net.thevpc.naru.api.access.NaruAccessDecision;
import net.thevpc.naru.api.access.NaruAccessPolicy;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruActor;
import net.thevpc.naru.api.access.NaruActorKind;
import net.thevpc.naru.api.access.NaruApprovalBroker;
import net.thevpc.naru.api.access.NaruApprovalTicket;
import net.thevpc.naru.api.access.NaruPermissionRule;
import net.thevpc.naru.api.access.NaruResource;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.access.NaruSubject;
import net.thevpc.naru.api.agent.NaruLogMode;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.elem.NArrayElementBuilder;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;
import net.thevpc.nuts.text.NMsg;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Session-scoped approval queue for {@code ASK} access decisions. Pending tickets
 * survive session state; approving always installs an explicit session-scoped
 * ALLOW rule ahead of the rule that asked, so the agent can never approve itself.
 */
public class NaruApprovalsExtension implements NaruApprovalBroker {

    private NaruSession session;
    private long seq;
    private final Map<String, NaruApprovalTicket> tickets = new LinkedHashMap<>();
    private final Map<String, Boolean> allowances = new LinkedHashMap<>();

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public int order() {
        return 210;
    }

    @Override
    public void open(NaruSession session) {
        this.session = session;
    }

    @Override
    public void load(NaruSession session, NElement state) {
        this.session = session;
        tickets.clear();
        allowances.clear();
        seq = 0;
        if (state == null || !state.isAnyObject()) {
            return;
        }
        NObjectElement o = state.asObject().get();
        seq = o.getLongValue("seq").orElse(0L);
        NElement tarr = o.get("tickets").orNull();
        if (tarr != null && tarr.isArray()) {
            for (NElement e : tarr.asArray().get()) {
                NaruApprovalTicket t = NaruApprovalTicket.ofElement(e);
                if (t != null) {
                    tickets.put(t.id(), t);
                    seq = Math.max(seq, numericSuffix(t.id()));
                }
            }
        }
        NElement aarr = o.get("allowances").orNull();
        if (aarr != null && aarr.isArray()) {
            for (NElement e : aarr.asArray().get()) {
                String k = e.asStringValue().orNull();
                if (k != null) allowances.put(k, Boolean.TRUE);
            }
        }
    }

    @Override
    public NElement save(NaruSession session) {
        NObjectElementBuilder root = NObjectElementBuilder.of();
        root.set("seq", seq);
        NArrayElementBuilder ta = NElement.ofArrayBuilder();
        for (NaruApprovalTicket t : tickets.values()) ta.add(t.toElement());
        root.set("tickets", ta.build());
        NArrayElementBuilder aa = NElement.ofArrayBuilder();
        for (String k : allowances.keySet()) aa.add(NElement.ofString(k));
        root.set("allowances", aa.build());
        return root.build();
    }

    private static long numericSuffix(String id) {
        if (id == null) return 0;
        int i = id.lastIndexOf('-');
        if (i < 0) return 0;
        try { return Long.parseLong(id.substring(i + 1)); } catch (RuntimeException e) { return 0; }
    }

    @Override
    public NaruApprovalTicket request(NaruTask task, NaruResource resource,
                                      NaruAction action, NaruAccessDecision decision) {
        long taskId = task == null ? -1L : task.id();
        NaruActor actor = task == null ? null : task.currentActor();
        NaruApprovalTicket created = null;
        NaruApprovalTicket result = null;
        synchronized (this) {
            for (NaruApprovalTicket t : tickets.values()) {
                if (t.status() == NaruApprovalTicket.Status.PENDING
                        && t.taskId() == taskId
                        && t.action().equals(action)
                        && t.resourceType().equals(resource.type())
                        && t.locator().equals(resource.locator())
                        && sameActor(t.actor(), actor)) {
                    return t;
                }
            }
            String id = "apr-" + (++seq);
            NaruPermissionRule rule = decision == null ? null : decision.matchedRule().orNull();
            NaruApprovalTicket ticket = new NaruApprovalTicket(
                    id, taskId, resource.type(), resource.locator(), action, actor,
                    rule == null ? null : rule.id(),
                    decision == null ? null : decision.reason(),
                    NaruApprovalTicket.Status.PENDING, Instant.now(), null);
            tickets.put(id, ticket);
            created = ticket;
            result = ticket;
        }
        // outside the lock: host listeners may call back into tickets()/pending()
        recordRequest(created);
        return result;
    }

    private void recordRequest(NaruApprovalTicket ticket) {
        if (session != null) {
            try {
                session.fireEvent("approval-requested", Map.of(
                        "ticket", NElement.ofString(ticket.id()),
                        "taskId", NElement.ofLong(ticket.taskId()),
                        "action", NElement.ofString(ticket.action().id()),
                        "resourceType", NElement.ofString(ticket.resourceType().id()),
                        "locator", NElement.ofString(ticket.locator())));
            } catch (RuntimeException ignored) {
            }
            NaruTask task = ticket.taskId() < 0 ? null : session.findTask(ticket.taskId()).orNull();
            if (task != null) {
                task.addHistory(NaruMessage.engine(NMsg.ofC(
                        "approval %s requested: %s may %s %s %s%s",
                        ticket.id(),
                        ticket.actor() == null ? "actor <unknown>" : ticket.actor().toString(),
                        ticket.action().id(), ticket.resourceType().id(), ticket.locator(),
                        ticket.ruleId() == null ? "" : " (rule " + ticket.ruleId() + ")")));
            }
        }
    }

    private static boolean sameActor(NaruActor a, NaruActor b) {
        if (a == null || b == null) return a == b;
        return a.kind() == b.kind() && a.id().equals(b.id());
    }

    @Override
    public synchronized List<NaruApprovalTicket> tickets() {
        return new ArrayList<>(tickets.values());
    }

    @Override
    public synchronized List<NaruApprovalTicket> pending() {
        List<NaruApprovalTicket> out = new ArrayList<>();
        for (NaruApprovalTicket t : tickets.values()) {
            if (t.status() == NaruApprovalTicket.Status.PENDING) out.add(t);
        }
        return out;
    }

    @Override
    public synchronized NaruApprovalTicket decide(String ticketId, boolean approve, boolean always) {
        NaruApprovalTicket t = ticketId == null ? null : tickets.get(ticketId);
        if (t == null) {
            throw new IllegalArgumentException("no such approval ticket '" + ticketId + "'");
        }
        if (t.status() != NaruApprovalTicket.Status.PENDING) {
            throw new IllegalArgumentException("approval ticket '" + ticketId + "' is already " + t.status());
        }
        NaruApprovalTicket.Status next;
        String ruleId = null;
        if (!approve) {
            next = NaruApprovalTicket.Status.DENIED;
        } else if (always) {
            next = NaruApprovalTicket.Status.APPROVED_ALWAYS;
            ruleId = "approval:" + t.id();
            installAlwaysRule(t, ruleId);
        } else {
            next = NaruApprovalTicket.Status.APPROVED_ONCE;
            allowances.put(allowanceKey(t.taskId(), t.resourceType(), t.locator(), t.action(), t.actor()), Boolean.TRUE);
        }
        NaruApprovalTicket updated = new NaruApprovalTicket(t.id(), t.taskId(), t.resourceType(),
                t.locator(), t.action(), t.actor(), t.ruleId(), t.reason(), next, t.createdAt(), Instant.now());
        tickets.put(t.id(), updated);
        recordDecision(updated, ruleId);
        return updated;
    }

    private void installAlwaysRule(NaruApprovalTicket t, String ruleId) {
        if (session == null) return;
        NaruAccessPolicy policy = session.accessPolicy();
        NaruPermissionRule rule = new NaruPermissionRule()
                .id(ruleId)
                .resourceType(t.resourceType())
                .patterns(t.locator())
                .actions(t.action())
                .effect(net.thevpc.naru.api.access.NaruAccessEffect.ALLOW)
                .source(NaruPermissionsExtension.SOURCE_SESSION)
                .createdAt(Instant.now())
                .description("approved always from " + t.id());
        if (t.actor() != null) {
            rule = rule.subjects(NaruSubject.actor(t.actor().id())).actorKind(t.actor().kind());
        }
        policy.putRule(rule);
        if (t.ruleId() != null && policy.rule(t.ruleId()).isPresent() && !t.ruleId().equals(ruleId)) {
            policy.moveRuleBefore(ruleId, t.ruleId());
        } else {
            policy.moveRule(ruleId, 0);
        }
    }

    private void recordDecision(NaruApprovalTicket ticket, String ruleId) {
        String message = "approval " + ticket.id() + " " + ticket.status().name().toLowerCase().replace('_', ' ')
                + (ruleId == null ? "" : " (rule " + ruleId + ")");
        if (session != null) {
            try {
                session.fireEvent("approval-decided", Map.of(
                        "ticket", NElement.ofString(ticket.id()),
                        "status", NElement.ofString(ticket.status().name()),
                        "rule", NElement.ofString(ruleId == null ? "" : ruleId)));
            } catch (RuntimeException ignored) {
            }
            NaruTask task = ticket.taskId() < 0 ? null : session.findTask(ticket.taskId()).orNull();
            if (task != null) {
                task.addHistory(NaruMessage.engine(NMsg.ofC(message)));
            }
        }
    }

    @Override
    public synchronized boolean consumeAllowance(NaruTask task, NaruResource resource, NaruAction action) {
        if (task == null) return false;
        String key = allowanceKey(task.id(), resource.type(), resource.locator(), action,
                task.currentActor());
        return allowances.remove(key) != null;
    }

    private static String allowanceKey(long taskId, NaruResourceType type, String locator,
                                       NaruAction action, NaruActor actor) {
        return taskId + "|" + type.id() + "|" + locator + "|" + action.id() + "|"
                + (actor == null ? "" : actor.kind() + ":" + actor.id());
    }

    public static NaruApprovalsExtension of(NaruSession session) {
        if (session == null || session.registry() == null) return null;
        return session.registry().extension(NAME, NaruApprovalsExtension.class).orNull();
    }
}
