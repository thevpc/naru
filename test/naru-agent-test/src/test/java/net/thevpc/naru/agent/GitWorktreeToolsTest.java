package net.thevpc.naru.agent;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.registry.NaruToolCallContextImpl;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.ext.tools.git.tools.GitWorktreeTools;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitWorktreeToolsTest {
    @BeforeAll
    static void require() {
        Nuts.require();
    }

    private static void git(Path dir, String... args) throws Exception {
        java.util.List<String> cmd = new java.util.ArrayList<>();
        cmd.add("git");
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(dir.toFile());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes());
        assertTrue(p.waitFor(30, TimeUnit.SECONDS));
        assertEquals(0, p.exitValue(), out);
    }

    @Test
    void addListAndRemoveWorktreeThroughTools() throws Exception {
        Path repo = Files.createTempDirectory("naru-worktree-");
        git(repo, "init", "-q");
        git(repo, "config", "user.email", "a@b.c");
        git(repo, "config", "user.name", "test");
        Files.writeString(repo.resolve("a.txt"), "hi\n");
        git(repo, "add", ".");
        git(repo, "commit", "-qm", "init");

        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(repo));
        NaruSession s = ws.newSession()
                .sessionDir(NPath.of(repo))
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(false)
                .build();
        NaruTask task = s.newTask(NaruTaskSpec.of());
        task.setWorkingDir(NPath.of(repo));

        String added = new GitWorktreeTools.AddTool().execute(
                new NaruToolCallContextImpl(Map.of("name", NElement.of("feature")), task));
        assertTrue(added.contains("Created worktree"), added);
        String path = added.lines().filter(l -> l.trim().startsWith("path:"))
                .findFirst().orElseThrow().split("path:", 2)[1].trim();
        assertTrue(Files.isDirectory(Path.of(path)), path);
        assertTrue(Files.isRegularFile(Path.of(path).resolve("a.txt")));

        String listed = new GitWorktreeTools.ListTool().execute(new NaruToolCallContextImpl(Map.of(), task));
        assertTrue(listed.contains(path), listed);
        assertTrue(listed.contains("naru/feature"), listed);

        String removed = new GitWorktreeTools.RemoveTool().execute(new NaruToolCallContextImpl(
                Map.of("path", NElement.of(path), "force", NElement.of(true)), task));
        assertTrue(removed.contains("Removed worktree"), removed);
        assertFalse(Files.exists(Path.of(path)), "worktree directory removed");
    }
}
