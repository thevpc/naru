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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FormatAutoDiscoveryTest {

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
        task.setTaskEnv(FormatAutoDiscovery.AUTO_PATH, NElement.of(binDir.toString()));
        return task;
    }

    private static Path fakeFormatter(Path binDir, String name) throws Exception {
        Files.createDirectories(binDir);
        Path script = binDir.resolve(name);
        Files.writeString(script, "#!/bin/sh\nfor a in \"$@\"; do file=\"$a\"; done\nprintf 'formatted\\n' > \"$file\"\n");
        script.toFile().setExecutable(true);
        return script;
    }

    @Test
    void autoDetectsFormatterWhenNoExplicitCommandMatches() throws Exception {
        Path base = Files.createTempDirectory("naru-format-auto-");
        Path bin = base.resolve("bin");
        fakeFormatter(bin, "gofmt");
        NaruTask task = task(bin);
        String result = FileToolHelper.fileWrite(task, "sample.go", "unformatted\n", null);
        assertTrue(result.contains("Auto-formatted sample.go"), result);
        assertEquals("formatted\n", task.resolve("sample.go").readString());
    }

    @Test
    void autoCanBeDisabled() throws Exception {
        Path base = Files.createTempDirectory("naru-format-auto-off-");
        Path bin = base.resolve("bin");
        fakeFormatter(bin, "gofmt");
        NaruTask task = task(bin);
        task.setTaskEnv(FormatAutoDiscovery.AUTO_ENABLED, NElement.of(false));
        String result = FileToolHelper.fileWrite(task, "sample.go", "unformatted\n", null);
        assertFalse(result.contains("Auto-formatted"), result);
        assertEquals("unformatted\n", task.resolve("sample.go").readString());
    }
}
