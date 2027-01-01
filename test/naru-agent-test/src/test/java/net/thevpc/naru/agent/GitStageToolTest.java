package net.thevpc.naru.agent;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.registry.NaruToolCallContextImpl;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.ext.tools.git.tools.GitStageTool;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitStageToolTest {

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

    @Test
    void stageHandlesAddedModifiedAndDeletedFiles() throws Exception {
        Path repo = Files.createTempDirectory("naru-git-stage-");
        git(repo, "init", "-b", "main");
        git(repo, "config", "user.email", "a@b.c");
        git(repo, "config", "user.name", "test");
        Files.writeString(repo.resolve("a.txt"), "a1\n");
        Files.writeString(repo.resolve("del.txt"), "bye\n");
        git(repo, "add", ".");
        git(repo, "commit", "-qm", "init");

        Files.writeString(repo.resolve("a.txt"), "a2\n");
        Files.writeString(repo.resolve("new.txt"), "new\n");
        Files.delete(repo.resolve("del.txt"));
        NaruTask task = task(repo);
        String result = new GitStageTool().execute(new NaruToolCallContextImpl(
                Map.of("path", NElement.of(".")), task));
        assertTrue(result.startsWith("Staged ."), result);
        String porcelain = git(repo, "status", "--porcelain");
        assertTrue(porcelain.contains("M  a.txt"), porcelain);
        assertTrue(porcelain.contains("A  new.txt"), porcelain);
        assertTrue(porcelain.contains("D  del.txt"), porcelain);
    }
}
