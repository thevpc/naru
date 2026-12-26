package net.thevpc.naru.api.access;

import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;
import net.thevpc.nuts.elem.NToElement;

import java.time.Instant;

/** One pending or decided access approval. */
public final class NaruApprovalTicket implements NToElement {

    public enum Status { PENDING, APPROVED_ONCE, APPROVED_ALWAYS, DENIED }

    private final String id;
    private final long taskId;
    private final NaruResourceType resourceType;
    private final String locator;
    private final NaruAction action;
    private final NaruActor actor;
    private final String ruleId;
    private final String reason;
    private final Status status;
    private final Instant createdAt;
    private final Instant decidedAt;

    public NaruApprovalTicket(String id, long taskId, NaruResourceType resourceType, String locator,
                              NaruAction action, NaruActor actor, String ruleId, String reason,
                              Status status, Instant createdAt, Instant decidedAt) {
        this.id = id;
        this.taskId = taskId;
        this.resourceType = resourceType;
        this.locator = locator;
        this.action = action;
        this.actor = actor;
        this.ruleId = ruleId;
        this.reason = reason;
        this.status = status == null ? Status.PENDING : status;
        this.createdAt = createdAt == null ? Instant.now() : createdAt;
        this.decidedAt = decidedAt;
    }

    public String id() { return id; }
    public long taskId() { return taskId; }
    public NaruResourceType resourceType() { return resourceType; }
    public String locator() { return locator; }
    public NaruAction action() { return action; }
    public NaruActor actor() { return actor; }
    public String ruleId() { return ruleId; }
    public String reason() { return reason; }
    public Status status() { return status; }
    public Instant createdAt() { return createdAt; }
    public Instant decidedAt() { return decidedAt; }

    public NaruApprovalTicket withStatus(Status next, Instant when) {
        return new NaruApprovalTicket(id, taskId, resourceType, locator, action, actor,
                ruleId, reason, next, createdAt, when);
    }

    @Override
    public NElement toElement() {
        NObjectElementBuilder o = NObjectElementBuilder.of()
                .set("id", id)
                .set("taskId", taskId)
                .set("resourceType", resourceType == null ? null : resourceType.id())
                .set("locator", locator)
                .set("action", action == null ? null : action.id())
                .set("status", status.name())
                .set("createdAt", createdAt.toString());
        if (actor != null) o.set("actor", actor.toElement());
        if (ruleId != null) o.set("ruleId", ruleId);
        if (reason != null) o.set("reason", reason);
        if (decidedAt != null) o.set("decidedAt", decidedAt.toString());
        return o.build();
    }

    public static NaruApprovalTicket ofElement(NElement element) {
        if (element == null || !element.isAnyObject()) {
            return null;
        }
        NObjectElement o = element.asObject().get();
        String id = o.getStringValue("id").orNull();
        if (id == null || id.isBlank()) {
            return null;
        }
        String rt = o.getStringValue("resourceType").orNull();
        String act = o.getStringValue("action").orNull();
        String created = o.getStringValue("createdAt").orNull();
        String decided = o.getStringValue("decidedAt").orNull();
        return new NaruApprovalTicket(
                id,
                o.getLongValue("taskId").orElse(-1L),
                rt == null ? NaruResourceType.ANY : NaruResourceType.of(rt),
                o.getStringValue("locator").orElse(""),
                act == null ? NaruAction.ANY : NaruAction.parse(act),
                o.get("actor").isPresent() ? NaruActor.of(o.get("actor").get()) : null,
                o.getStringValue("ruleId").orNull(),
                o.getStringValue("reason").orNull(),
                Status.valueOf(o.getStringValue("status").orElse("PENDING")),
                created == null ? Instant.now() : Instant.parse(created),
                decided == null ? null : Instant.parse(decided)
        );
    }

    @Override
    public String toString() {
        return id + " " + status + " " + action + " " + resourceType + " " + locator
                + (actor == null ? "" : " for " + actor);
    }
}
