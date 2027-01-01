package net.thevpc.naru.desktop.model;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspaceBuilder;
import net.thevpc.naru.desktop.host.TurnApiHost;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.GraphicsEnvironment;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The same session model/widget pipeline booted over TurnApiHost: eager handle activation gives
 * the model a live session for its panes, and directive output flows through the shared
 * InteractionHost transcript seam.
 */
class TurnApiHostModelTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    @Test
    void sessionModelBootsOverHandleAndDirectiveOutputReachesTheTranscript() throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(),
                "the model boots a session with a display-backed host");
        NPath dir = NPath.ofTempFolder("naru-turn-host-model-" + System.nanoTime());
        TurnApiHost[] hostRef = new TurnApiHost[1];
        NaruSessionModel[] modelRef = new NaruSessionModel[1];
        SwingUtilities.invokeAndWait(() -> {
            TurnApiHost host = new TurnApiHost();
            host.startFlushTimer();
            hostRef[0] = host;
            modelRef[0] = new NaruSessionModel(
                    () -> NaruWorkspaceBuilder.of().projectDirectory(dir).build(), dir, host);
        });
        TurnApiHost host = hostRef[0];
        NaruSessionModel model = modelRef[0];
        try {
            SwingUtilities.invokeAndWait(model::start);
            long deadline = System.currentTimeMillis() + 120_000;
            while (System.currentTimeMillis() < deadline
                    && (model.session() == null || !model.isRunning() || model.isBooting())) {
                Thread.sleep(50);
            }
            NaruSession session = model.session();
            assertNotNull(session, "handle-backed model must expose a live session after eager open");
            assertTrue(model.isRunning());
            assertFalse(model.isBooting());
            assertEquals(session, host.liveSession(), "the live session is the handle's session");
            deadline = System.currentTimeMillis() + 5_000;
            while (System.currentTimeMillis() < deadline
                    && (model.tasks() == null || model.tasks().isEmpty())) {
                Thread.sleep(50);
            }
            assertNotNull(model.tasks());
            assertTrue(model.tasks().size() >= 1, "the interactive task exists before the first turn");

            CountDownLatch finished = new CountDownLatch(1);
            AtomicReference<String> failure = new AtomicReference<>("not-run");
            SwingUtilities.invokeAndWait(() -> {
                String rejected = model.submitDirective("/print hello-through-turn-host", f -> {
                    failure.set(f);
                    finished.countDown();
                });
                assertNull(rejected, "directive should be accepted: " + rejected);
            });
            assertTrue(finished.await(30, TimeUnit.SECONDS), "directive did not finish");
            assertNull(failure.get(), "directive failed: " + failure.get());

            deadline = System.currentTimeMillis() + 10_000;
            while (System.currentTimeMillis() < deadline && !onEdt(() -> hasHello(model))) {
                Thread.sleep(50);
            }
            assertTrue(onEdt(() -> hasHello(model)),
                    "directive output did not reach the transcript through TurnApiHost");
        } finally {
            SwingUtilities.invokeAndWait(model::shutdown);
        }
    }

    private static boolean hasHello(NaruSessionModel model) {
        return model.transcript().blocks().stream()
                .anyMatch(b -> b.text().contains("hello-through-turn-host"));
    }

    private static boolean onEdt(ThrowingSupplier<Boolean> body) throws Exception {
        boolean[] out = new boolean[1];
        SwingUtilities.invokeAndWait(() -> {
            try {
                out[0] = body.get();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        return out[0];
    }

    interface ThrowingSupplier<T> {
        T get() throws Exception;
    }
}
