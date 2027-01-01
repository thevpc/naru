package net.thevpc.naru.ext.tools.fs;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LspAutoDiscoveryTest {

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    private static NaruTask task(Path binDir) {
        Path root = binDir.getParent().resolve("work-" + System.nanoTime());
        try { Files.createDirectories(root); } catch (Exception ignored) { }
        NaruWorkspace ws = NaruWorkspace.of().projectDirectory(NPath.of(root));
        NaruSession s = ws.newSession()
                .sessionDir(NPath.of(root))
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(false)
                .build();
        NaruTask task = s.newTask(NaruTaskSpec.of());
        task.setWorkingDir(NPath.of(root));
        task.setTaskEnv(LspAutoDiscovery.AUTO_PATH, NElement.of(binDir.toString()));
        task.setTaskEnv(LspDiagnostics.TIMEOUT, NElement.of(15));
        return task;
    }

    private static Path fakeServer(Path binDir, String name, String className) throws Exception {
        Files.createDirectories(binDir);
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String cp = System.getProperty("surefire.test.class.path");
        if (cp == null || cp.isBlank()) cp = System.getProperty("java.class.path");
        Path script = binDir.resolve(name);
        Files.writeString(script, "#!/bin/sh\nexec \"" + java + "\" -cp \"" + cp.replace("\\", "\\\\")
                + "\" '" + className + "'\n");
        script.toFile().setExecutable(true);
        return script;
    }

    @Test
    void discoversInstalledServerAndFeedsDiagnosticsAfterWrite() throws Exception {
        Path base = Files.createTempDirectory("naru-lsp-auto-");
        Path bin = base.resolve("bin");
        fakeServer(bin, "jdtls", LspToolsTest.FakeToolLspServer.class.getName());
        NaruTask task = task(bin);
        Path javaFile = task.resolve("Sample.java").toFile().get().toPath();
        assertTrue(LspAutoDiscovery.commandFor(task, javaFile) != null, "auto command should be found");
        String result = FileToolHelper.fileWrite(task, javaFile.toString(), "class Sample {}\n", null);
        assertTrue(result.contains("LSP diagnostics for Sample.java"), result);
        assertTrue(result.contains("bad token"), result);
    }

    @Test
    void autoCanBeDisabledAndUnknownExtensionIsIgnored() throws Exception {
        Path base = Files.createTempDirectory("naru-lsp-auto-off-");
        Path bin = base.resolve("bin");
        fakeServer(bin, "jdtls", LspToolsTest.FakeToolLspServer.class.getName());
        NaruTask task = task(bin);
        Path javaFile = task.resolve("Other.java").toFile().get().toPath();
        task.setTaskEnv(LspAutoDiscovery.AUTO_ENABLED, NElement.of(false));
        String result = FileToolHelper.fileWrite(task, javaFile.toString(), "class Other {}\n", null);
        assertFalse(result.contains("LSP diagnostics"), result);

        Path txt = task.resolve("note.txt").toFile().get().toPath();
        task.setTaskEnv(LspAutoDiscovery.AUTO_ENABLED, NElement.of(true));
        assertNull(LspAutoDiscovery.commandFor(task, txt));
    }
}
