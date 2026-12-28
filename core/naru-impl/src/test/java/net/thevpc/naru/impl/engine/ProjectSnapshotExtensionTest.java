package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.store.NaruVersionRef;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;

public class ProjectSnapshotExtensionTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    private static NaruSession newSession(NPath dir) {
        NaruWorkspace agent = NaruWorkspace.of();
        agent.projectDirectory(dir);
        return agent.newSession()
                .sessionDir(dir)
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(true)
                .build();
    }

    @Test
    void restoringAVersionRestoresProjectFilesCreatedDeletedAndChangedSince() throws Exception {
        NPath dir = NPath.ofTempFolder("naru-snapshots-" + System.nanoTime());
        NaruSession session = newSession(dir);
        Assertions.assertTrue(session.registry()
                        .extension(ProjectSnapshotExtension.NAME, net.thevpc.naru.api.registry.NaruSessionExtension.class).isPresent(),
                "snapshot extension must be discovered: " + session.registry().sessionExtensions().stream()
                        .map(net.thevpc.naru.api.registry.NaruSessionExtension::name).toList());
        NaruTask task = session.newTask(NaruTaskSpec.of().name("chat"));
        Files.writeString(dir.resolve("a.txt").toFile().get().toPath(), "one\n");
        Files.writeString(dir.resolve("b.txt").toFile().get().toPath(), "old\n");
        task.addHistory(NaruMessage.user("first"));
        session.save();
        NaruVersionRef v1 = session.versionStore().commit("baseline", "one");
        Assertions.assertEquals(1L, v1.seq());

        Files.writeString(dir.resolve("a.txt").toFile().get().toPath(), "two\n");
        Files.delete(dir.resolve("b.txt").toFile().get().toPath());
        Files.writeString(dir.resolve("c.txt").toFile().get().toPath(), "new\n");
        task.addHistory(NaruMessage.assistant("second"));
        session.save();
        NaruVersionRef v2 = session.versionStore().commit("progress", "two");
        Assertions.assertEquals(2L, v2.seq());

        session.versionStore().restore("one");
        Assertions.assertEquals("one\n", dir.resolve("a.txt").readString());
        Assertions.assertEquals("old\n", dir.resolve("b.txt").readString());
        Assertions.assertFalse(dir.resolve("c.txt").exists(),
                "files created after the snapshotted version are removed");

        session.versionStore().restore("two");
        Assertions.assertEquals("two\n", dir.resolve("a.txt").readString());
        Assertions.assertFalse(dir.resolve("b.txt").exists());
        Assertions.assertEquals("new\n", dir.resolve("c.txt").readString());
    }

    @Test
    void exceedingTheByteCapSkipsTheSnapshotInsteadOfWritingAPartialTree() throws Exception {
        NPath dir = NPath.ofTempFolder("naru-snapshots-cap-" + System.nanoTime());
        NaruSession session = newSession(dir);
        session.setSessionEnv(ProjectSnapshotExtension.MAX_BYTES_KEY,
                net.thevpc.nuts.elem.NElement.of(4L));
        NaruTask task = session.newTask(NaruTaskSpec.of().name("chat"));
        Files.writeString(dir.resolve("big.txt").toFile().get().toPath(), "more than four bytes\n");
        task.addHistory(NaruMessage.user("first"));
        session.save();
        session.versionStore().commit("baseline", "one");
        Assertions.assertFalse(
                dir.resolve(".naru/local/snapshots/1").exists(),
                "an over-cap snapshot must not produce a restore directory");

        Files.writeString(dir.resolve("big.txt").toFile().get().toPath(), "changed\n");
        session.versionStore().restore("one");
        Assertions.assertEquals("changed\n", dir.resolve("big.txt").readString(),
                "a version without a snapshot leaves files untouched");
    }
}
