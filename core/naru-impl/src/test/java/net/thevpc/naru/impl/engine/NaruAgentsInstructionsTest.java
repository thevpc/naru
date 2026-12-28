package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruSource;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelRequest;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class NaruAgentsInstructionsTest {

    @TempDir
    Path temp;

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    @Test
    void globalThenNearestDirectoryWithClaudeFallback() throws Exception {
        Path home = Files.createDirectories(temp.resolve("home"));
        Path config = Files.createDirectories(temp.resolve("config"));
        Path repo = Files.createDirectories(temp.resolve("repo"));
        Path web = Files.createDirectories(repo.resolve("packages/web"));
        Path opencodeDir = Files.createDirectories(config.resolve("opencode"));
        Files.writeString(opencodeDir.resolve("AGENTS.md"), "global agents");
        Files.writeString(Files.createDirectories(repo.resolve("packages")).resolve("CLAUDE.md"), "packages claude");
        Files.writeString(web.resolve("AGENTS.md"), "web agents");
        Files.writeString(web.resolve("CLAUDE.md"), "web claude ignored");
        Files.writeString(repo.resolve("AGENTS.md"), "root agents");
        Files.writeString(repo.resolve("CLAUDE.md"), "root claude ignored");

        List<AgentsInstructions.Instruction> found = AgentsInstructions.discover(
                NPath.of(home), NPath.of(config), NPath.of(repo), NPath.of(web));

        Assertions.assertEquals(List.of("AGENTS.md", "AGENTS.md", "CLAUDE.md", "AGENTS.md"),
                found.stream().map(i -> i.file().name()).toList());
        Assertions.assertEquals(List.of("global agents", "web agents", "packages claude", "root agents"),
                found.stream().map(i -> read(i.file())).toList());
        Assertions.assertEquals(List.of(AgentsInstructions.Scope.GLOBAL,
                        AgentsInstructions.Scope.FOLDER,
                        AgentsInstructions.Scope.FOLDER,
                        AgentsInstructions.Scope.PROJECT),
                found.stream().map(AgentsInstructions.Instruction::scope).toList());
        Assertions.assertEquals(List.of(NaruSource.USER_HOME, NaruSource.FOLDER,
                        NaruSource.FOLDER, NaruSource.PROJECT),
                found.stream().map(AgentsInstructions.Instruction::source).toList());
    }

    @Test
    void globalFallsBackToClaudeOnlyWhenOpencodeAgentsIsAbsent() throws Exception {
        Path home = Files.createDirectories(temp.resolve("home2"));
        Path config = Files.createDirectories(temp.resolve("config2"));
        Files.createDirectories(home.resolve(".claude"));
        Files.writeString(home.resolve(".claude/CLAUDE.md"), "claude global");

        List<AgentsInstructions.Instruction> claudeFallback = AgentsInstructions.discover(
                NPath.of(home), NPath.of(config), null, null);
        Assertions.assertEquals(1, claudeFallback.size());
        Assertions.assertEquals("CLAUDE.md", claudeFallback.get(0).file().name());
        Assertions.assertTrue(read(claudeFallback.get(0).file()).contains("claude global"));

        Path opencode = Files.createDirectories(config.resolve("opencode"));
        Files.writeString(opencode.resolve("AGENTS.md"), "opencode global");
        List<AgentsInstructions.Instruction> agentsWins = AgentsInstructions.discover(
                NPath.of(home), NPath.of(config), null, null);
        Assertions.assertEquals(1, agentsWins.size());
        Assertions.assertEquals("AGENTS.md", agentsWins.get(0).file().name());
        Assertions.assertTrue(read(agentsWins.get(0).file()).contains("opencode global"));
    }

    @Test
    void taskContextLoadsAgentsFilesForProjectSources() throws Exception {
        Path repo = Files.createDirectories(temp.resolve("repo-context"));
        Path web = Files.createDirectories(repo.resolve("packages/web"));
        Files.writeString(repo.resolve("AGENTS.md"), "ROOT-GUIDANCE-MARKER");
        Files.writeString(repo.resolve("CLAUDE.md"), "ROOT-CLAUDE-MUST-NOT-LOAD");
        Files.writeString(Files.createDirectories(repo.resolve("packages")).resolve("CLAUDE.md"),
                "PACKAGES-CLAUDE-MARKER");
        Files.writeString(web.resolve("AGENTS.md"), "WEB-GUIDANCE-MARKER");

        NaruWorkspace workspace = NaruWorkspace.of();
        workspace.projectDirectory(NPath.of(repo));
        NaruSession session = workspace.newSession()
                .sessionDir(NPath.of(repo))
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(false)
                .build();
        NaruTask task = session.newTask(NaruTaskSpec.of());
        task.model(new NaruModelConfig("fake", "agents-test"));
        task.setWorkingDir(NPath.of(web));

        NaruModelRequest request = task.context(NaruSource.PROJECT, NaruSource.FOLDER);
        String all = String.join("\n", request.messages().stream()
                .map(NaruMessage::getFilteredContent).filter(x -> x != null).toList());

        Assertions.assertTrue(all.contains("### FOLDER INSTRUCTIONS (AGENTS.md):"), all);
        Assertions.assertTrue(all.contains("WEB-GUIDANCE-MARKER"), all);
        Assertions.assertTrue(all.contains("### FOLDER INSTRUCTIONS (CLAUDE.md):"), all);
        Assertions.assertTrue(all.contains("PACKAGES-CLAUDE-MARKER"), all);
        Assertions.assertTrue(all.contains("### PROJECT INSTRUCTIONS (AGENTS.md):"), all);
        Assertions.assertTrue(all.contains("ROOT-GUIDANCE-MARKER"), all);
        Assertions.assertFalse(all.contains("ROOT-CLAUDE-MUST-NOT-LOAD"), all);
        Assertions.assertTrue(all.indexOf("WEB-GUIDANCE-MARKER") < all.indexOf("PACKAGES-CLAUDE-MARKER"));
        Assertions.assertTrue(all.indexOf("PACKAGES-CLAUDE-MARKER") < all.indexOf("ROOT-GUIDANCE-MARKER"));

        NaruModelRequest projectOnly = task.context(NaruSource.USER);
        String none = String.join("\n", projectOnly.messages().stream()
                .map(NaruMessage::getFilteredContent).filter(x -> x != null).toList());
        Assertions.assertFalse(none.contains("ROOT-GUIDANCE-MARKER"), none);
    }

    private static String read(NPath file) {
        return file.readString();
    }
}
