package net.thevpc.naru.desktop.model;

import net.thevpc.naru.api.agent.NaruRole;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruSessionNameSource;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.store.NaruRestoreResult;
import net.thevpc.naru.api.store.NaruVersionRef;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.desktop.host.InteractionHost;
import net.thevpc.naru.desktop.support.TestHosts;
import net.thevpc.naru.desktop.util.EDT;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionsModelTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    @BeforeEach
    void strict() {
        EDT.setStrict(true);
    }

    @AfterEach
    void relaxed() {
        EDT.setStrict(false);
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static void onEdt(ThrowingRunnable body) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try {
                body.run();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    private static NaruSession newSession(NPath dir) {
        NaruWorkspace workspace = NaruWorkspace.of();
        workspace.projectDirectory(dir);
        return workspace.newSession()
                .sessionDir(dir)
                .interaction(TestHosts.newHost())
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
    void commitRefreshDiffLabelRestoreAndDetachThroughTheModel() throws Exception {
        NPath dir = NPath.ofTempFolder("naru-desktop-versions-" + System.nanoTime());
        NaruSession session = newSession(dir);
        NaruTask task = session.newTask(NaruTaskSpec.of().name("chat"));
        task.addHistory(NaruMessage.user("first"));
        session.rename("v1-name", NaruSessionNameSource.USER);

        VersionsModel model = new VersionsModel();
        onEdt(() -> {
            model.attach(session);
            assertTrue(model.isAttached());
            assertTrue(model.versions().isEmpty());
            assertNull(model.head());
        });

        // commit() auto-saves, so a fresh session needs no prior manual save
        NaruVersionRef one = model.commit("baseline", "one");
        assertEquals(1L, one.seq());
        onEdt(() -> {
            model.refresh();
            assertEquals(1, model.versions().size());
            assertEquals(1L, model.head().seq());
            assertEquals("one", model.find(1).label());
        });

        task.addHistory(NaruMessage.assistant("second"));
        session.rename("v2-name", NaruSessionNameSource.USER);
        NaruVersionRef two = model.commit("progress", null);
        assertEquals(2L, two.seq());
        onEdt(() -> {
            model.refresh();
            assertEquals(List.of(2L, 1L), model.versions().stream().map(NaruVersionRef::seq).toList());
            assertEquals(2L, model.head().seq());
        });

        NaruRestoreResult.Diff diff = model.diff("one", "2");
        assertFalse(diff.isEmpty());
        assertTrue(diff.changed().containsKey("task " + task.id()), diff.changed().toString());

        NaruVersionRef labeled = model.label("2", "two");
        assertEquals("two", labeled.label());
        assertThrows(IllegalStateException.class, () -> model.label("1", "two"),
                "a label already on one version cannot be stolen by another");
        onEdt(() -> {
            model.refresh();
            assertEquals("two", model.find(2).label());
        });

        NaruRestoreResult restored = model.restore("one");
        assertTrue(restored.isComplete(), restored.problems().toString());
        assertEquals("v1-name", session.name());
        NaruTask restoredTask = session.findTask(task.id()).orNull();
        assertNotNull(restoredTask);
        assertEquals(List.of("first"), said(restoredTask));

        onEdt(() -> {
            model.refresh();
            assertEquals(2, model.versions().size(), "restoring does not rewrite committed history");
            assertEquals(2L, model.head().seq());
            model.detach();
            assertFalse(model.isAttached());
            assertTrue(model.versions().isEmpty());
            assertNull(model.head());
        });
    }
}
