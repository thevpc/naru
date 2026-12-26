package net.thevpc.naru.desktop.model;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspaceBuilder;
import net.thevpc.naru.api.agent.NaruInputMode;
import net.thevpc.naru.desktop.host.InteractionHost;
import net.thevpc.naru.desktop.support.TestHosts;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.GraphicsEnvironment;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DirectiveHostParityTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    @Test
    void exitInvokesTheHostExitHandlerAndBufferUpdatesTheInputMode() throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(),
                "the desktop model boots a session with a display-backed host");
        NPath dir = NPath.ofTempFolder("naru-directive-host-parity-" + System.nanoTime());
        NaruSessionModel[] holder = new NaruSessionModel[1];
        SwingUtilities.invokeAndWait(() -> {
            InteractionHost host = TestHosts.newHost();
            host.startFlushTimer();
            holder[0] = new NaruSessionModel(
                    () -> NaruWorkspaceBuilder.of().projectDirectory(dir).build(), dir, host);
        });
        NaruSessionModel model = holder[0];
        try {
            SwingUtilities.invokeAndWait(model::start);
            long deadline = System.currentTimeMillis() + 120_000;
            while (System.currentTimeMillis() < deadline
                    && (model.session() == null || !model.isRunning())) {
                Thread.sleep(50);
            }
            NaruSession session = model.session();
            assertTrue(session != null && model.isRunning(), "session did not boot: " + model.statusText());

            runDirective(model, "/buffer on");
            assertEquals(NaruInputMode.BLOC, model.inputMode(),
                    "/buffer on must be visible through the model's input mode");
            runDirective(model, "/buffer off");
            assertEquals(NaruInputMode.LINE, model.inputMode());

            AtomicInteger exits = new AtomicInteger();
            AtomicReference<String> exitFailure = new AtomicReference<>("not-completed");
            CountDownLatch exitDone = new CountDownLatch(1);
            SwingUtilities.invokeAndWait(() -> {
                model.setExitHandler(exits::incrementAndGet);
                String rejected = model.submitDirective("/exit", failure -> {
                    exitFailure.set(failure);
                    exitDone.countDown();
                });
                assertNull(rejected, "the /exit directive should be accepted");
            });
            assertTrue(exitDone.await(15, TimeUnit.SECONDS), "the /exit directive did not finish");
            assertNull(exitFailure.get(), "/exit is a normal exit request, not a directive failure");
            assertEquals(1, exits.get(), "the host exit handler runs exactly once");
            assertEquals("exit requested", onEdt(() -> model.statusText()));
        } finally {
            SwingUtilities.invokeAndWait(model::shutdown);
        }
    }

    private static void runDirective(NaruSessionModel model, String line) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<String> failure = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            String rejected = model.submitDirective(line, f -> {
                failure.set(f);
                done.countDown();
            });
            assertNull(rejected, () -> "rejected directive " + line + ": " + rejected);
        });
        assertTrue(done.await(60, TimeUnit.SECONDS), "directive did not finish: " + line);
        assertNull(failure.get(), () -> "directive failed: " + line + ": " + failure.get());
        // the model refreshes task state in the directive's onFinished EDT step
        SwingUtilities.invokeAndWait(() -> {
        });
    }

    private static <T> T onEdt(ThrowingSupplier<T> body) throws Exception {
        Object[] out = new Object[1];
        SwingUtilities.invokeAndWait(() -> {
            try {
                out[0] = body.get();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        @SuppressWarnings("unchecked")
        T typed = (T) out[0];
        return typed;
    }

    interface ThrowingSupplier<T> {
        T get() throws Exception;
    }
}
