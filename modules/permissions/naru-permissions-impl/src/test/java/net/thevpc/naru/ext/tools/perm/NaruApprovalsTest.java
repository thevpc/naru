package net.thevpc.naru.ext.tools.perm;

import net.thevpc.naru.api.access.NaruAccessDecision;
import net.thevpc.naru.api.access.NaruAccessEffect;
import net.thevpc.naru.api.access.NaruAccessPolicy;
import net.thevpc.naru.api.access.NaruAccessRequest;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruActor;
import net.thevpc.naru.api.access.NaruApprovalBroker;
import net.thevpc.naru.api.access.NaruApprovalTicket;
import net.thevpc.naru.api.access.NaruPermissionRule;
import net.thevpc.naru.api.access.NaruResource;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.registry.DefaultNaruToolset;
import net.thevpc.naru.api.registry.NaruDirective;
import net.thevpc.naru.api.routine.NaruStmtResult;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.impl.engine.NaruSessionImpl;
import net.thevpc.naru.impl.registry.NaruDirectiveCallContextImpl;
import net.thevpc.naru.impl.registry.NaruRegistryImpl;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class NaruApprovalsTest {

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    private static NaruSessionImpl sessionWithListTool() {
        NaruSessionImpl s = NaruPermissionsTestSupport.session();
        s.registry().registerSessionExtension(new NaruApprovalsExtension());
        ((NaruRegistryImpl) s.registry()).registerToolset(new DefaultNaruToolset("permissions",
                List.of(new PermissionListTool())));
        return s;
    }

    @Test
    public void approvalsExtensionIsDiscoveredByDefaultSessions() {
        net.thevpc.naru.api.agent.NaruWorkspace workspace = net.thevpc.naru.api.agent.NaruWorkspace.of();
        net.thevpc.nuts.io.NPath dir = net.thevpc.nuts.io.NPath.ofTempFolder("naru-approvals-spi");
        workspace.projectDirectory(dir);
        net.thevpc.naru.api.agent.NaruSession s = workspace.newSession()
                .sessionDir(dir)
                .build();
        assertTrue(s.registry().extension(NaruApprovalsExtension.NAME, NaruApprovalsExtension.class).isPresent(),
                "default sessions discover the approvals extension through NComponent SPI");
        assertNotNull(NaruApprovalBroker.of(s),
                "library hosts resolve the broker through the API static seam");
    }

    private static NaruStmtResult approval(NaruTask task, String arg) {
        NaruDirective dir = new NaruPermissionsDirectiveProvider.NaruApprovalDirective();
        return task.invokeDirective(dir, new NaruDirectiveCallContextImpl("approval", arg, task));
    }

    private static void askList(NaruSessionImpl s) {
        s.accessPolicy().putRule(new NaruPermissionRule()
                .id("ask-list").resourceType(NaruResourceType.TOOL).patterns("permission_list")
                .actions(NaruAction.CALL).effect(NaruAccessEffect.ASK)
                .source(NaruPermissionsExtension.SOURCE_SESSION));
    }

    @Test
    public void askIsADecisionButNotAnAllow() {
        NaruSessionImpl s = NaruPermissionsTestSupport.session();
        askList(s);
        NaruAccessDecision d = s.accessPolicy().check(
                NaruAccessRequest.of(NaruResource.tool("permission_list", Set.of()), NaruAction.CALL,
                        NaruActor.user("alice")));
        assertFalse(d.allowed());
        assertTrue(d.requiresApproval());
        assertEquals(NaruAccessEffect.ASK, d.effect());
        assertTrue(NaruPermissionsUtil.parseEffect("ask") == NaruAccessEffect.ASK);
        assertTrue(NaruPermissionsUtil.parseEffect("approval") == NaruAccessEffect.ASK);
    }

    @Test
    public void blockedToolCreatesTicketAndApproveOnceAllowsRetry() {
        NaruSessionImpl s = sessionWithListTool();
        NaruTask task = NaruPermissionsTestSupport.task(s);
        askList(s);

        String blocked = s.registry().dispatch("permission_list", Map.of(), task);
        assertTrue(blocked.startsWith("APPROVAL REQUIRED apr-1"), blocked);
        NaruApprovalsExtension ext = NaruApprovalsExtension.of(s);
        assertNotNull(ext);
        assertEquals(1, ext.pending().size());
        assertTrue(task.history().stream().anyMatch(m -> m.getFilteredContent() != null
                        && m.getFilteredContent().contains("approval apr-1 requested")),
                "the human sees the request in the task history, not only in the tool result");

        // Pending tickets survive the session extension state round-trip.
        NaruApprovalsExtension reloaded = new NaruApprovalsExtension();
        reloaded.load(s, ext.save(s));
        assertEquals(1, reloaded.pending().size());
        assertEquals("apr-1", reloaded.pending().get(0).id());

        NaruStmtResult approved = approval(task, "approve apr-1");
        assertEquals(0, approved.exitCode());
        assertTrue(ext.pending().isEmpty());
        assertTrue(s.registry().dispatch("permission_list", Map.of(), task).contains("ask-list"),
                "the approved call runs on retry");
        // allowance is consumed: a second retry must ask again
        String blockedAgain = s.registry().dispatch("permission_list", Map.of(), task);
        assertTrue(blockedAgain.startsWith("APPROVAL REQUIRED apr-2"), blockedAgain);
    }

    @Test
    public void approveAlwaysInstallsSessionAllowRuleAheadOfAskRule() {
        NaruSessionImpl s = sessionWithListTool();
        NaruTask task = NaruPermissionsTestSupport.task(s);
        askList(s);

        assertTrue(s.registry().dispatch("permission_list", Map.of(), task).startsWith("APPROVAL REQUIRED"));
        NaruStmtResult approved = approval(task, "approve apr-1 --always");
        assertEquals(0, approved.exitCode());
        NaruAccessPolicy policy = s.accessPolicy();
        NaruPermissionRule allow = policy.rule("approval:apr-1").orNull();
        assertNotNull(allow);
        assertEquals(NaruAccessEffect.ALLOW, allow.effect());
        assertEquals(NaruPermissionsExtension.SOURCE_SESSION, allow.source());
        int allowIndex = policy.rules().indexOf(allow);
        int askIndex = policy.rules().indexOf(policy.rule("ask-list").get());
        assertTrue(allowIndex < askIndex, "allow-always must precede the ASK rule it answers");
        assertTrue(s.registry().dispatch("permission_list", Map.of(), task).contains("ask-list"),
                "the approved call runs without a ticket");
    }

    @Test
    public void denyKeepsTheCallBlockedAndReportsMissingTickets() {
        NaruSessionImpl s = sessionWithListTool();
        NaruTask task = NaruPermissionsTestSupport.task(s);
        askList(s);
        assertTrue(s.registry().dispatch("permission_list", Map.of(), task).startsWith("APPROVAL REQUIRED apr-1"));

        NaruStmtResult denied = approval(task, "deny apr-1");
        assertEquals(0, denied.exitCode());
        assertEquals(NaruApprovalTicket.Status.DENIED,
                NaruApprovalsExtension.of(s).tickets().stream()
                        .filter(t -> t.id().equals("apr-1")).findFirst().get().status());
        assertTrue(s.registry().dispatch("permission_list", Map.of(), task).startsWith("APPROVAL REQUIRED apr-2"),
                "deny does not grant an allowance");
        NaruStmtResult missing = approval(task, "approve nope");
        assertNotNull(missing.errorValue());
    }

    @Test
    public void agentsCannotListOrDecideApprovals() {
        NaruSessionImpl s = NaruPermissionsTestSupport.session();
        NaruPermissionsBuiltins.install(s.accessPolicy());
        NaruTask agent = s.newTask(net.thevpc.naru.api.task.NaruTaskSpec.of()
                .actor(NaruActor.agent("a1", s.user())));
        NaruStmtResult r = approval(agent, "list");
        assertNotNull(r.errorValue(), "the human-only approval directive is denied to an agent");
        assertTrue(r.errorValue().asStringValue().orElse("").contains("permission denied"), r.errorValue().toString());
    }
}
