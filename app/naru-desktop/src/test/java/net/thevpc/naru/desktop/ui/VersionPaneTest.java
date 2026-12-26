package net.thevpc.naru.desktop.ui;

import net.thevpc.naru.api.agent.NaruRole;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruSessionNameSource;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.desktop.host.InteractionHost;
import net.thevpc.naru.desktop.support.TestHosts;
import net.thevpc.naru.desktop.model.NaruSessionModel;
import net.thevpc.naru.desktop.util.EDT;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.GraphicsEnvironment;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionPaneTest {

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

    private static <T> T onEdtReturn(Supplier<T> body) throws Exception {
        Object[] result = new Object[1];
        SwingUtilities.invokeAndWait(() -> result[0] = body.get());
        @SuppressWarnings("unchecked")
        T typed = (T) result[0];
        return typed;
    }

    private static void await(BooleanSupplier condition, String what) throws Exception {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            if (onEdtReturn(condition::getAsBoolean)) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("timed out waiting for " + what);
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
    void versionsOpenAtHeadDiffAgainstPreviousAndActionsRefreshTheList() throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(),
                "the pane is exercised with its Swing components attached");
        NPath dir = NPath.ofTempFolder("naru-desktop-version-pane-" + System.nanoTime());
        NaruSession session = newSession(dir);
        NaruTask task = session.newTask(NaruTaskSpec.of().name("chat"));
        task.addHistory(NaruMessage.user("first"));
        session.rename("v1-name", NaruSessionNameSource.USER);
        session.save();
        session.versionStore().commit("baseline", "one");
        task.addHistory(NaruMessage.assistant("second"));
        session.rename("v2-name", NaruSessionNameSource.USER);
        session.save();
        session.versionStore().commit("progress", null);

        NaruSessionModel[] sessionModelRef = new NaruSessionModel[1];
        VersionPane[] paneRef = new VersionPane[1];

        onEdt(() -> {
            sessionModelRef[0] = new NaruSessionModel(() -> {
                throw new IllegalStateException("the test attaches the version model directly");
            }, dir, TestHosts.newHost());
            sessionModelRef[0].versions().attach(session);
            VersionPane pane = new VersionPane(sessionModelRef[0]);
            paneRef[0] = pane;
            assertEquals(2, pane.versionCount());
            assertTrue(pane.summaryText().contains("2 versions"), pane.summaryText());
            assertTrue(pane.summaryText().contains("HEAD #2"), pane.summaryText());
            assertEquals(2L, pane.selectedVersionSequence(), "the newest/HEAD version opens first");
        });
        VersionPane pane = paneRef[0];
        NaruSessionModel sessionModel = sessionModelRef[0];
        await(() -> pane.detailText().contains("Compare to #1")
                        && !pane.detailText().contains("comparing…"),
                "selected #2 diff against previous #1");
        onEdt(() -> {
            assertTrue(pane.detailText().contains("changed:"), pane.detailText());
            assertTrue(pane.selectVersion(1));
        });
        await(() -> pane.detailText().contains("Compare to #2")
                        && !pane.detailText().contains("comparing…"),
                "selected #1 diff against HEAD #2");

        task.addHistory(NaruMessage.user("third"));
        onEdt(() -> pane.commitVersion("third turn", "three"));
        await(() -> !pane.isBusy() && pane.versionCount() == 3
                        && pane.noteText().contains("Committed #3"),
                "committing a third version");
        onEdt(() -> {
            assertEquals(3L, pane.selectedVersionSequence());
            assertTrue(pane.summaryText().contains("HEAD #3"), pane.summaryText());
        });

        onEdt(() -> pane.labelSelected("release"));
        await(() -> !pane.isBusy() && pane.noteText().contains("Labeled #3 as release"),
                "labeling version #3");
        assertEquals(3L, session.versionStore().find("release").get().seq());

        onEdt(() -> assertTrue(pane.selectVersion(1)));
        onEdt(pane::restoreSelected);
        await(() -> !pane.isBusy() && pane.noteText().contains("Restored #1"),
                "restoring version #1");
        NaruTask restoredTask = session.findTask(task.id()).orNull();
        assertTrue(restoredTask != null);
        assertEquals(List.of("first"), said(restoredTask));

        onEdt(pane::gcVersions);
        await(() -> !pane.isBusy() && pane.noteText().contains("Cleaned"),
                "cleaning versions");
        assertEquals(3, session.versionStore().list().size(),
                "the default cleanup policy keeps recent versions");

        onEdt(() -> {
            pane.dispose();
            sessionModel.versions().detach();
        });
    }
}
