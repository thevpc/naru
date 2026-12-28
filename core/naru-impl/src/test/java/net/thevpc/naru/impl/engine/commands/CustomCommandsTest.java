package net.thevpc.naru.impl.engine.commands;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.registry.NaruDirective;
import net.thevpc.naru.api.routine.NaruStmtResult;
import net.thevpc.naru.api.spawn.NaruAgentProfile;
import net.thevpc.naru.api.spawn.NaruAgentProfiles;
import net.thevpc.naru.api.stmt.NaruStatement;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.engine.stmt.NaruPromptStmt;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.naru.impl.registry.NaruDirectiveCallContextImpl;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CustomCommandsTest {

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
                .configureDefaults(true)
                .build();
    }

    @Test
    void discoversNestedMarkdownCommandsWithFrontmatter() throws Exception {
        Path dir = Files.createTempDirectory("naru-cmd-discover-");
        Path commands = Files.createDirectories(dir.resolve(".opencode/commands"));
        Files.createDirectories(commands.resolve("team"));
        Files.writeString(commands.resolve("review.md"), """
                ---
                description: Review code for correctness
                agent: plan
                model: openai/gpt-4o#high
                subagent: false
                ---
                Review $ARGUMENTS. Report bugs first.
                """);
        Files.writeString(commands.resolve("team/check.md"),
                "Check $1 and then $2.\n");

        NaruSession session = session(dir);
        Map<String, CustomCommand> found = CustomCommands.discover(session);
        assertTrue(found.containsKey("review"), found.keySet().toString());
        assertTrue(found.containsKey("team/check"), found.keySet().toString());
        CustomCommand review = found.get("review");
        assertEquals("Review code for correctness", review.description());
        assertEquals("plan", review.agent());
        assertEquals("openai/gpt-4o#high", review.model());
        assertEquals(Boolean.FALSE, review.subagent());
        assertTrue(review.template().startsWith("Review $ARGUMENTS"), review.template());

        NaruDirective directive = session.registry().findDirective("review").orNull();
        assertNotNull(directive, "the command must be registered as a slash directive");
        assertEquals("Review code for correctness", directive.getDescription());
    }

    @Test
    void expandsArgumentsPositionsAndFallback() {
        assertEquals("Review src/A.java for bugs",
                CustomCommands.expandTemplate("Review $ARGUMENTS for bugs", "src/A.java"));
        assertEquals("Compare api with stable branch.",
                CustomCommands.expandTemplate("Compare $1 with $2.", "api stable branch"));
        assertEquals("Check two words and tail here.",
                CustomCommands.expandTemplate("Check $1 and $2.", "\"two words\" tail here"));
        assertEquals("Explain clearly.\n\nsrc/cache.ts",
                CustomCommands.expandTemplate("Explain clearly.", "src/cache.ts"));
    }

    @Test
    void configCommandsOverrideFilesAndAppearInReload() throws Exception {
        Path dir = Files.createTempDirectory("naru-cmd-config-");
        Path commands = Files.createDirectories(dir.resolve(".opencode/commands"));
        Files.writeString(commands.resolve("review.md"), "File template $ARGUMENTS");
        NaruSession session = session(dir);
        session.setSessionEnv(CustomCommands.CONFIG_KEY,
                NElementReader.ofJson().read("{\"review\":{\"template\":\"Config $1\",\"description\":\"configured\"},\"audit\":\"Audit $ARGUMENTS\"}"));
        CustomCommandsExtension ext = session.registry()
                .extension(CustomCommandsExtension.NAME, CustomCommandsExtension.class).orNull();
        assertNotNull(ext, "custom commands extension must be discovered");
        ext.reload();
        assertEquals("Config $1", ext.commands().get("review").template());
        assertEquals("Audit $ARGUMENTS", ext.commands().get("audit").template());
    }

    @Test
    void directivePrependsPromptAndExpandsShellBlocks() throws Exception {
        Path dir = Files.createTempDirectory("naru-cmd-exec-");
        Path commands = Files.createDirectories(dir.resolve(".opencode/commands"));
        Files.writeString(commands.resolve("inspect.md"), "Inspect $ARGUMENTS:\n!`printf shell-ok`");
        NaruSession session = session(dir);
        NaruTask task = session.newTask(NaruTaskSpec.of().name("parent"));
        task.addToolTag("exec");
        NaruDirective directive = session.registry().findDirective("inspect").orNull();
        assertNotNull(directive);
        NaruStmtResult result = directive.execute(
                new NaruDirectiveCallContextImpl("inspect", "src/Main.java", task));
        assertTrue(result.isSuccess(), String.valueOf(result));
        NaruStatement next = task.peekStatement().orNull();
        assertTrue(next instanceof NaruPromptStmt, "expected a prompt statement, got " + next);
        String prompt = ((NaruPromptStmt) next).prompt();
        assertTrue(prompt.contains("Inspect src/Main.java"), prompt);
        assertTrue(prompt.contains("shell-ok"), prompt);
    }

    @Test
    void discoversOpenCodeAgentProfilesWithPermissionsAndNestedIds() throws Exception {
        Path dir = Files.createTempDirectory("naru-agent-profile-");
        Path agents = Files.createDirectories(dir.resolve(".opencode/agents"));
        Path team = Files.createDirectories(agents.resolve("team"));
        Files.writeString(agents.resolve("reviewer.md"), """
                ---
                description: Reviews changes
                mode: subagent
                model: anthropic/claude-sonnet-5-5#high
                permissions:
                  - action: edit
                    resource: "*"
                    effect: deny
                  - action: shell
                    resource: "*"
                    effect: deny
                ---
                You review code without editing it.
                """);
        Files.writeString(team.resolve("explorer.md"), """
                ---
                description: Search only
                mode: all
                ---
                Explore the codebase.
                """);
        NaruSession session = session(dir);
        NaruAgentProfile p = NaruAgentProfiles.find(session, "reviewer").orNull();
        assertNotNull(p);
        assertEquals("subagent", p.mode());
        assertTrue(p.isSubagent());
        assertFalse(p.isPrimary());
        assertEquals("anthropic/claude-sonnet-5-5#high", p.model());
        assertTrue(p.system().contains("without editing"), p.system());
        assertEquals(2, p.permissions().size());
        assertEquals("edit", p.permissions().get(0).action());
        assertEquals("deny", p.permissions().get(0).effect());

        NaruAgentProfile nested = NaruAgentProfiles.find(session, "team/explorer").orNull();
        assertNotNull(nested);
        assertEquals("all", nested.mode());
        assertTrue(nested.isPrimary());
        assertTrue(nested.canRunAsSubagent());
        assertTrue(nested.system().contains("Explore"));
    }
}
