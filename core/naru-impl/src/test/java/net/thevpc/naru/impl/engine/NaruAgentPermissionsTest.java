package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.access.NaruAccessDecision;
import net.thevpc.naru.api.access.NaruAccessEffect;
import net.thevpc.naru.api.access.NaruAccessGuard;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruActor;
import net.thevpc.naru.api.access.NaruResource;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.spawn.NaruAgentPermissions;
import net.thevpc.naru.api.spawn.NaruAgentProfile;
import net.thevpc.naru.api.spawn.NaruAgentProfiles;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NaruAgentPermissionsTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    private static NaruSession session(Path dir) {
        NPath root = NPath.of(dir);
        NaruWorkspace ws = NaruWorkspace.of();
        ws.projectDirectory(root);
        return ws.newSession()
                .sessionDir(root)
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(false)
                .build();
    }

    @Test
    void mapSyntaxAndProfileRulesEnforceScopedDenyAskAllowPerAgentActor() throws Exception {
        Path dir = Files.createTempDirectory("naru-agent-perms-");
        Path agents = Files.createDirectories(dir.resolve(".opencode/agents"));
        Files.writeString(agents.resolve("reviewer.md"), """
                ---
                description: Reviews without editing
                mode: subagent
                permission:
                  edit: deny
                  bash:
                    "git push*": ask
                    "*": allow
                  web_fetch: deny
                  "*": ask
                ---
                Review the code.
                """);
        NaruSession s = session(dir);
        NaruAgentProfile profile = NaruAgentProfiles.find(s, "reviewer").orNull();
        assertNotNull(profile);
        assertEquals(5, profile.permissions().size(), profile.permissions().toString());
        assertEquals("edit", profile.permissions().get(0).action());
        assertEquals("deny", profile.permissions().get(0).effect());
        assertEquals("bash", profile.permissions().get(1).action());
        assertEquals("git push*", profile.permissions().get(1).resource());
        assertEquals("ask", profile.permissions().get(1).effect());
        assertEquals("bash", profile.permissions().get(2).action());
        assertEquals("*", profile.permissions().get(2).resource());
        assertEquals("allow", profile.permissions().get(2).effect());

        // the broad edit deny revokes write, but the scoped bash deny does not revoke exec
        assertEquals(java.util.List.of("write"), NaruAgentPermissions.revokedTags(profile));

        NaruAgentPermissions.apply(s, profile);
        NaruActor agentActor = NaruAgentPermissions.actorFor(s, profile, NaruActor.user("alice"));
        assertEquals("reviewer", agentActor.id());
        assertTrue(agentActor.isAgent());
        assertEquals("alice", agentActor.owner().id());
        NaruTask agent = s.newTask(NaruTaskSpec.of().actor(agentActor));
        NaruTask user = s.newTask(NaruTaskSpec.of());
        NPath file = NPath.of(dir).resolve("src/Main.java");

        NaruAccessDecision write = NaruAccessGuard.check(agent,
                NaruResource.of(NaruResourceType.FILE, file.toString()), NaruAction.WRITE);
        assertFalse(write.allowed(), write.toString());
        assertEquals(NaruAccessEffect.DENY, write.effect());
        assertTrue(write.matchedRule().get().id().startsWith("agent-reviewer-"), write.toString());

        NaruAccessDecision push = NaruAccessGuard.check(agent,
                NaruResource.shell("git push origin main"), NaruAction.EXECUTE);
        assertEquals(NaruAccessEffect.ASK, push.effect(), push.toString());
        NaruAccessDecision status = NaruAccessGuard.check(agent,
                NaruResource.shell("git status"), NaruAction.EXECUTE);
        assertTrue(status.allowed(), status.toString());
        NaruAccessDecision fetch = NaruAccessGuard.check(agent,
                NaruResource.url("https://example.test/x"), NaruAction.FETCH);
        assertEquals(NaruAccessEffect.DENY, fetch.effect(), fetch.toString());

        // rules are scoped to the agent actor: the user is not restricted
        NaruAccessDecision userWrite = NaruAccessGuard.check(user,
                NaruResource.of(NaruResourceType.FILE, file.toString()), NaruAction.WRITE);
        assertTrue(userWrite.allowed(), userWrite.toString());
        NaruAccessDecision userPush = NaruAccessGuard.check(user,
                NaruResource.shell("git push origin main"), NaruAction.EXECUTE);
        assertTrue(userPush.allowed(), userPush.toString());

        // re-applying replaces the previous profile rules rather than accumulating them
        int firstCount = s.accessPolicy().rules(NaruAgentPermissions.source(profile)).size();
        NaruAgentPermissions.apply(s, profile);
        assertEquals(firstCount, s.accessPolicy().rules(NaruAgentPermissions.source(profile)).size());
    }

    @Test
    void broadDenyStillRevokesTagAndToolExclusionWhileScopedDenyDoesNot() {
        NaruAgentProfile profile = new NaruAgentProfile("writer", null, "subagent", null, null, false,
                java.util.List.of(
                        new NaruAgentProfile.Permission("edit", "*", "deny"),
                        new NaruAgentProfile.Permission("bash", "rm *", "deny"),
                        new NaruAgentProfile.Permission("image_generate", "*", "deny")),
                null);
        assertEquals(java.util.List.of("write"), NaruAgentPermissions.revokedTags(profile));
        assertEquals(java.util.List.of("image_generate"), NaruAgentPermissions.excludedTools(profile));
    }
}
