package net.thevpc.naru.ext.tools.fs;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FilePostEditTasksTest {
    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    private static NaruTask task(PathLike dir) {
        NPath root = dir == null ? NPath.ofTempFolder("naru-post-edit-" + System.nanoTime()) : dir.path;
        NaruWorkspace agent = NaruWorkspace.of();
        agent.projectDirectory(root);
        NaruSession s = agent.newSession()
                .sessionDir(root)
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(false)
                .sessionListener(null)
                .directiveFilter(null)
                .toolFilter(null)
                .tagFilter(null)
                .build();
        NaruTask task = s.newTask(NaruTaskSpec.of());
        task.setWorkingDir(root);
        return task;
    }

    private record PathLike(NPath path) {
    }

    @Test
    void formatterRunsBeforeDiagnosticsAndOutputIsFedBack() {
        NaruTask task = task(null);
        task.setTaskEnv(FilePostEditTasks.FORMAT_COMMANDS,
                NElementReader.ofJson().read("{\"txt\":\"sed -i 's/foo/FOO/' {file}\"}"));
        task.setTaskEnv(FilePostEditTasks.DIAGNOSTICS_COMMANDS,
                NElementReader.ofJson().read("{\"txt\":\"grep -n FOO {file} || true\"}"));

        String result = FileToolHelper.fileWrite(task, "sample.txt", "foo\nbar\n", null);
        assertTrue(result.startsWith("Wrote file successfully."), result);
        assertTrue(result.contains("Auto-formatted sample.txt"), result);
        assertTrue(result.contains("Diagnostics for sample.txt"), result);
        assertTrue(result.contains("1:FOO"), result);
        assertTrue(task.resolve("sample.txt").readString().contains("FOO"));
        assertFalse(task.resolve("sample.txt").readString().contains("foo"));
    }

    @Test
    void enabledFalseSkipsConfiguredCommands() {
        NaruTask task = task(null);
        task.setTaskEnv(FilePostEditTasks.FORMAT_COMMANDS,
                NElementReader.ofJson().read("{\"txt\":\"sed -i 's/foo/FOO/' {file}\"}"));
        task.setTaskEnv(FilePostEditTasks.DIAGNOSTICS_COMMANDS,
                NElementReader.ofJson().read("{\"txt\":\"echo SHOULD-NOT-APPEAR\"}"));
        task.setTaskEnv(FilePostEditTasks.FORMAT_ENABLED, NElement.of(false));
        task.setTaskEnv(FilePostEditTasks.DIAGNOSTICS_ENABLED, NElement.of(false));

        String result = FileToolHelper.fileWrite(task, "sample.txt", "foo\n", null);
        assertFalse(result.contains("Auto-formatted"), result);
        assertFalse(result.contains("SHOULD-NOT-APPEAR"), result);
        assertTrue(task.resolve("sample.txt").readString().contains("foo"));
    }

    @Test
    void mapMatchesExtensionAndWildcard() {
        NaruTask task = task(null);
        task.setTaskEnv(FilePostEditTasks.FORMAT_COMMANDS,
                NElementReader.ofJson().read("{\"*.java\":\"format-java\",\"*\":\"format-any\"}"));
        NPath javaFile = task.resolve("Main.java");
        NPath txtFile = task.resolve("notes.txt");
        assertTrue("format-java".equals(FilePostEditTasks.commandFor(task, FilePostEditTasks.FORMAT_COMMANDS, javaFile)));
        assertTrue("format-any".equals(FilePostEditTasks.commandFor(task, FilePostEditTasks.FORMAT_COMMANDS, txtFile)));
    }
}
