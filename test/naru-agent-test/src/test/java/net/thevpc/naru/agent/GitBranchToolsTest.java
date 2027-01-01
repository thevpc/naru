package net.thevpc.naru.agent;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.registry.NaruToolCallContextImpl;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.ext.tools.git.tools.GitBranchTools;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitBranchToolsTest {

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    private static String git(Path dir, String... args) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(dir.toFile());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes());
        assertTrue(p.waitFor(30, TimeUnit.SECONDS));
        assertEquals(0, p.exitValue(), out);
        return out.trim();
    }

    private static NaruTask task(Path repo) {
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(repo));
        NaruSession s = ws.newSession()
                .sessionDir(NPath.of(repo))
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(false)
                .build();
        NaruTask t = s.newTask(NaruTaskSpec.of());
        t.setWorkingDir(NPath.of(repo));
        return t;
    }

    private static String call(NaruTask task, net.thevpc.naru.api.registry.NaruTool tool, Map<String, NElement> args) {
        return tool.execute(new NaruToolCallContextImpl(args, task));
    }

    @Test
    void createsListsAndSwitchesBranchesWithDirtyGuard() throws Exception {
        Path repo = Files.createTempDirectory("naru-git-branch-");
        git(repo, "init", "-b", "main");
        git(repo, "config", "user.email", "a@b.c");
        git(repo, "config", "user.name", "test");
        Files.writeString(repo.resolve("a.txt"), "a\n");
        git(repo, "add", ".");
        git(repo, "commit", "-qm", "init");
        NaruTask task = task(repo);

        String created = call(task, new GitBranchTools.CreateTool(), Map.of("name", NElement.of("feature/x")));
        assertTrue(created.contains("Created branch feature/x"), created);
        assertEquals("feature/x", git(repo, "branch", "--show-current"));
        String list = call(task, new GitBranchTools.ListTool(), Map.of());
        assertTrue(list.contains("* feature/x"), list);
        assertTrue(list.contains("  main"), list);

        Files.writeString(repo.resolve("a.txt"), "dirty\n");
        String blocked = call(task, new GitBranchTools.SwitchTool(), Map.of("name", NElement.of("main")));
        assertTrue(blocked.startsWith("ERROR: working tree has uncommitted changes"), blocked);
        assertEquals("feature/x", git(repo, "branch", "--show-current"));

        String forced = call(task, new GitBranchTools.SwitchTool(),
                Map.of("name", NElement.of("main"), "force", NElement.of(true)));
        assertTrue(forced.contains("Switched to branch main"), forced);
        assertEquals("main", git(repo, "branch", "--show-current"));
        assertFalse(call(task, new GitBranchTools.SwitchTool(), Map.of("name", NElement.of("main")))
                .startsWith("ERROR"));
    }
}
