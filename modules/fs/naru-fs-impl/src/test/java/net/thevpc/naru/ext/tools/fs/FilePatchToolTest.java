package net.thevpc.naru.ext.tools.fs;

import net.thevpc.naru.api.access.NaruAccessEffect;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruPermissionRule;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.registry.NaruToolCallContextImpl;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FilePatchToolTest {

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    private static NaruTask task() {
        NPath dir = NPath.ofTempFolder("naru-patch-" + System.nanoTime());
        NaruWorkspace ws = NaruWorkspace.of();
        ws.projectDirectory(dir);
        NaruSession s = ws.newSession()
                .sessionDir(dir)
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(false)
                .build();
        NaruTask t = s.newTask(NaruTaskSpec.of());
        t.setWorkingDir(dir);
        return t;
    }

    private static String apply(NaruTask task, String patch, String path, Boolean dry) {
        Map<String, NElement> args = new java.util.LinkedHashMap<>();
        args.put("patch", NElement.of(patch));
        if (path != null) args.put("path", NElement.of(path));
        if (dry != null) args.put("dry", NElement.of(dry));
        return new FilePatchTool().execute(new NaruToolCallContextImpl(args, task));
    }

    @Test
    void modifiesCreatesAndDeletesMultipleFiles() {
        NaruTask task = task();
        task.resolve("a.txt").writeString("one\ntwo\nthree\n");
        task.resolve("del.txt").writeString("bye\n");
        String patch = """
                diff --git a/a.txt b/a.txt
                --- a/a.txt
                +++ b/a.txt
                @@ -1,3 +1,3 @@
                 one
                -two
                +TWO
                 three
                diff --git a/new.txt b/new.txt
                new file mode 100644
                --- /dev/null
                +++ b/new.txt
                @@ -0,0 +1,2 @@
                +hello
                +world
                diff --git a/del.txt b/del.txt
                --- a/del.txt
                +++ /dev/null
                @@ -1,1 +0,0 @@
                -bye
                """;
        String result = apply(task, patch, null, null);
        assertTrue(result.startsWith("Applied patch to 3 files:"), result);
        assertTrue(result.contains("a.txt (modified, 1 hunk)"), result);
        assertTrue(result.contains("new.txt (created, 1 hunk)"), result);
        assertTrue(result.contains("del.txt (deleted, 1 hunk)"), result);
        assertEquals("one\nTWO\nthree\n", task.resolve("a.txt").readString());
        assertEquals("hello\nworld\n", task.resolve("new.txt").readString());
        assertFalse(task.resolve("del.txt").exists());
    }

    @Test
    void appliesHeaderlessSingleFilePatchAndDryRun() {
        NaruTask task = task();
        task.resolve("x.txt").writeString("alpha\nbeta\n");
        String patch = """
                @@ -1,2 +1,2 @@
                 alpha
                -beta
                +gamma
                """;
        String dry = apply(task, patch, "x.txt", true);
        assertTrue(dry.startsWith("DRY RUN SUCCESS:"), dry);
        assertTrue(dry.contains("x.txt (modified, 1 hunk)"), dry);
        assertEquals("alpha\nbeta\n", task.resolve("x.txt").readString());

        String result = apply(task, patch, "x.txt", false);
        assertTrue(result.startsWith("Applied patch to 1 file:"), result);
        assertEquals("alpha\ngamma\n", task.resolve("x.txt").readString());
    }

    @Test
    void failureIsAtomicAcrossFiles() {
        NaruTask task = task();
        task.resolve("good.txt").writeString("good\n");
        task.resolve("bad.txt").writeString("bad\n");
        String patch = """
                --- a/good.txt
                +++ b/good.txt
                @@ -1 +1 @@
                -good
                +GOOD
                --- a/bad.txt
                +++ b/bad.txt
                @@ -1 +1 @@
                -wrong-context
                +BAD
                """;
        String result = apply(task, patch, null, null);
        assertTrue(result.startsWith("ERROR: deletion mismatch"), result);
        assertEquals("good\n", task.resolve("good.txt").readString());
        assertEquals("bad\n", task.resolve("bad.txt").readString());
    }

    @Test
    void writePermissionIsCheckedForTargets() {
        NaruTask task = task();
        task.resolve("secret").mkdirs();
        task.resolve("secret/x.txt").writeString("old\n");
        task.session().accessPolicy().putRule(new NaruPermissionRule()
                .id("deny-patch-write")
                .resourceType(NaruResourceType.FILE)
                .patterns("secret/**")
                .actions(NaruAction.WRITE)
                .effect(NaruAccessEffect.DENY));
        String patch = """
                --- a/secret/x.txt
                +++ b/secret/x.txt
                @@ -1 +1 @@
                -old
                +new
                """;
        String result = apply(task, patch, null, null);
        assertTrue(result.startsWith("ERROR: permission denied"), result);
        assertTrue(result.contains("deny-patch-write"), result);
        assertEquals("old\n", task.resolve("secret/x.txt").readString());
    }

    @Test
    void preservesNoTrailingNewline() {
        NaruTask task = task();
        task.resolve("n.txt").writeString("a\nb");
        String patch = """
                --- a/n.txt
                +++ b/n.txt
                @@ -1,2 +1,2 @@
                 a
                -b
                +B
                \\ No newline at end of file
                """;
        String result = apply(task, patch, null, null);
        assertTrue(result.startsWith("Applied patch"), result);
        assertEquals("a\nB", task.resolve("n.txt").readString());
    }
}
