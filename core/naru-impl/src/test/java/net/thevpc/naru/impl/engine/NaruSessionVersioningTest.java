package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.agent.NaruRole;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruSessionNameSource;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.store.NaruRestoreResult;
import net.thevpc.naru.api.store.NaruVersionRef;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.engine.scheduler.NaruTaskImpl;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;

/**
 * Version commits are bound to the live session: a commit snapshots its current state, a restore
 * applies a committed state back to the same live session and persists it as current state, and a
 * diff reports the task-level change between two versions.
 */
@Timeout(60)
public class NaruSessionVersioningTest {

    @BeforeAll
    public static void setUpWorkspace() {
        Nuts.require();
    }

    private static NaruSession newSession(NPath dir) {
        NaruWorkspace agent = NaruWorkspace.of();
        agent.projectDirectory(dir);
        return agent.newSession()
                .sessionDir(dir)
                .interaction(new NaruStreamInteraction(o -> {
                }))
                .configureDefaults(false)
                .build();
    }

    private static List<String> said(NaruTask task) {
        return task.history().stream()
                .filter(m -> m.getRole() == NaruRole.user || m.getRole() == NaruRole.assistant)
                .map(NaruMessage::getFilteredContent)
                .toList();
    }

    @Test
    public void commitSnapshotRestoreAndDiffWorkThroughTheBoundHandle() {
        NPath dir = NPath.ofTempFolder("naru-versions-" + System.nanoTime());
        NaruSession session = newSession(dir);
        NaruTaskImpl task = (NaruTaskImpl) session.newTask(NaruTaskSpec.of().name("chat"));
        task.addHistory(NaruMessage.user("first"));
        session.rename("version-one-name", NaruSessionNameSource.USER);
        session.save();

        NaruVersionRef v1 = session.versionStore().commit("baseline", "one");
        Assertions.assertEquals(1L, v1.seq());
        Assertions.assertEquals("one", v1.label());
        Assertions.assertTrue(v1.isHead());
        Assertions.assertEquals(1L, session.versionStore().head().get().seq());

        task.addHistory(NaruMessage.assistant("second"));
        session.rename("version-two-name", NaruSessionNameSource.USER);
        session.save();
        NaruVersionRef v2 = session.versionStore().commit("progress", null);
        Assertions.assertEquals(2L, v2.seq());
        Assertions.assertEquals(List.of(2L, 1L),
                session.versionStore().list().stream().map(NaruVersionRef::seq).toList());

        NaruVersionRef duplicate = session.versionStore().commit("again", null);
        Assertions.assertEquals(2L, duplicate.seq(),
                "committing unchanged state returns the existing version instead of filling history");
        Assertions.assertEquals(2, session.versionStore().list().size());

        NaruRestoreResult.Diff diff = session.versionStore().diff("one", "2");
        Assertions.assertFalse(diff.isEmpty(), "two turns apart must report a task diff");
        Assertions.assertTrue(diff.changed().containsKey("task " + task.id()),
                "diff reports the task whose history changed: " + diff.changed());
        Assertions.assertTrue(diff.changed().get("task " + task.id()).contains("history"),
                diff.changed().get("task " + task.id()));

        NaruRestoreResult restored = session.versionStore().restore("one");
        Assertions.assertTrue(restored.isComplete(), "restore problems: " + restored.problems());
        Assertions.assertEquals(1, restored.tasksRestored());
        Assertions.assertTrue(restored.messagesRestored() >= 1);
        Assertions.assertEquals("version-one-name", session.name());
        NaruTask after = session.findTask(task.id()).orNull();
        Assertions.assertNotNull(after, "the task from the version is live again");
        Assertions.assertEquals(List.of("first"), said(after));
        Assertions.assertEquals(2, session.versionStore().list().size(),
                "restoring does not delete committed history");
        Assertions.assertEquals(2L, session.versionStore().head().get().seq(),
                "HEAD is not moved by a restore");
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> session.versionStore().restore("no-such-version"),
                "a saved session rejects an unknown version by name");

        // the restored state is the live store now, so a fresh activation reads it back
        NaruSession reloaded = newSession(dir);
        reloaded.load(session.uuid());
        NaruTask back = reloaded.findTask(task.id()).orNull();
        Assertions.assertNotNull(back);
        Assertions.assertEquals(List.of("first"), said(back));
        Assertions.assertEquals("version-one-name", reloaded.name());
    }

    @Test
    public void restoreRejectsUnknownVersionAndUnsavedCommitSaysWhy() {
        NPath dir = NPath.ofTempFolder("naru-versions-unsaved-" + System.nanoTime());
        NaruSession session = newSession(dir);
        Assertions.assertThrows(IllegalStateException.class,
                () -> session.versionStore().commit("first", null),
                "an unsaved session has no store location to commit into");
        Assertions.assertThrows(IllegalStateException.class,
                () -> session.versionStore().restore("no-such-version"),
                "an unsaved session says to save first rather than claiming a version is missing");
    }
}
