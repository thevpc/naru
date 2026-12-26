package net.thevpc.naru.ext.tools.perm;

import net.thevpc.naru.api.access.NaruAccessEffect;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruPermissionRule;
import net.thevpc.naru.api.access.NaruResource;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.impl.engine.NaruSessionImpl;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Event-driven rules: a rule can be injected by firing {@code perm.grant} rather
 * than by calling a directive or a tool, which is how a host or a hook adds a
 * permission without an API in the middle.
 */
public class NaruPermissionsEventsTest {

    @BeforeAll
    public static void setUpWorkspace() {
        Nuts.require();
    }

    /** A session with the extension installed, so its listener sees fired events. */
    private static NaruSessionImpl sessionWithExtension() {
        NaruSessionImpl s = NaruPermissionsTestSupport.session();
        new NaruPermissionsExtension().open(s);
        return s;
    }

    @Test
    public void grantEventAddsASessionRule() {
        NaruSessionImpl s = sessionWithExtension();

        s.fireEvent(NaruPermissionsEvents.GRANT, Map.of(
                "id", NElement.of("evt-allow"),
                "type", NElement.of("tool"),
                "pattern", NElement.of("echo_tool"),
                "actions", NElement.of("call"),
                "effect", NElement.of("allow")));

        NaruPermissionRule r = s.accessPolicy().rule("evt-allow").orNull();
        assertNotNull(r, "the event installed a rule");
        assertEquals(NaruResourceType.TOOL, r.resourceType());
        assertEquals(NaruAccessEffect.ALLOW, r.effect());
        assertEquals(NaruPermissionsExtension.SOURCE_SESSION, r.source(),
                "an event-injected rule rides the session state");
    }

    @Test
    public void revokeEventRemovesARule() {
        NaruSessionImpl s = sessionWithExtension();
        s.fireEvent(NaruPermissionsEvents.GRANT,
                Map.of("id", NElement.of("r1"),
                        "type", NElement.of("tool"),
                        "pattern", NElement.of("t"),
                        "effect", NElement.of("deny")));
        assertTrue(s.accessPolicy().rule("r1").isPresent());

        s.fireEvent(NaruPermissionsEvents.REVOKE, Map.of("id", NElement.of("r1")));

        assertTrue(s.accessPolicy().rule("r1").isEmpty());
    }

    @Test
    public void defaultEventChangesTheFallback() {
        NaruSessionImpl s = sessionWithExtension();
        assertEquals(NaruAccessEffect.ALLOW, s.accessPolicy().defaultEffect());

        s.fireEvent(NaruPermissionsEvents.DEFAULT, Map.of("effect", NElement.of("deny")));

        assertEquals(NaruAccessEffect.DENY, s.accessPolicy().defaultEffect());
    }

    @Test
    public void deniedDecisionEmitsAuditEventAndIsKeptForDoctor() {
        NaruSessionImpl s = NaruPermissionsTestSupport.session();
        NaruPermissionsExtension ext = new NaruPermissionsExtension();
        s.registry().registerSessionExtension(ext);
        s.accessPolicy().putRule(new NaruPermissionRule()
                .id("deny-echo")
                .resourceType(NaruResourceType.TOOL)
                .patterns("echo")
                .actions(NaruAction.CALL)
                .effect(NaruAccessEffect.DENY));

        var decision = s.accessPolicy().check(
                NaruResource.tool("echo", java.util.Set.of()),
                NaruAction.CALL, s.userActor());
        assertTrue(decision.effect() == NaruAccessEffect.DENY);

        assertTrue(s.eventLog().scan(0, e -> NaruPermissionsEvents.DENIED.equals(e.name()))
                        .stream().anyMatch(e -> "deny-echo".equals(
                                e.payload("ruleId") == null ? null : e.payload("ruleId").asStringValue().orNull())),
                "a denied check must append perm.denied with the responsible rule");
        assertTrue(ext.recentDenials().stream().anyMatch(d -> "echo".equals(d.locator())
                && "deny-echo".equals(d.ruleId())));
    }

    @Test
    public void grantHonoursAnExplicitIndexAndSource() {
        NaruSessionImpl s = sessionWithExtension();
        s.fireEvent(NaruPermissionsEvents.GRANT, Map.of("id", NElement.of("a"),
                "type", NElement.of("tool"),
                "pattern", NElement.of("a")));
        s.fireEvent(NaruPermissionsEvents.GRANT,
                Map.of("id", NElement.of("b"),
                        "type", NElement.of("tool"),
                        "pattern", NElement.of("b"),
                        "source", NElement.of("hook:ci"),
                        "index", NElement.of("0")));

        NaruPermissionRule b = s.accessPolicy().rule("b").orNull();
        assertNotNull(b);
        assertEquals("hook:ci", b.source());
        assertEquals("b", s.accessPolicy().rules().get(0).id());
    }
}
