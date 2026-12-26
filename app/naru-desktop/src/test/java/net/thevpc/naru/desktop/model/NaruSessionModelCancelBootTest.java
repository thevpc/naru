package net.thevpc.naru.desktop.model;

import net.thevpc.naru.desktop.host.InteractionHost;
import net.thevpc.naru.desktop.support.TestHosts;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A session that is still opening can be cancelled for deletion instead of blocking the row. */
class NaruSessionModelCancelBootTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    @Test
    void cancellingABootReturnsPromptlyAndLeavesNoSessionToSave() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        NaruSessionModel[] holder = new NaruSessionModel[1];
        onEdt(() -> {
            InteractionHost host = TestHosts.newHost();
            holder[0] = new NaruSessionModel(() -> {
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return null;
            }, NPath.ofTempFolder("naru-cancel-boot-" + System.nanoTime()), host);
            holder[0].start();
        });
        assertTrue(entered.await(5, TimeUnit.SECONDS), "boot worker started");
        assertTrue(onEdtReturn(() -> holder[0].isBooting()));

        long t0 = System.nanoTime();
        onEdt(() -> holder[0].shutdown());
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(elapsedMs < 2_000, "shutdown must not wait for the opening workspace: " + elapsedMs + " ms");
        assertTrue(onEdtReturn(() -> holder[0].isClosed()));
        assertFalse(onEdtReturn(() -> holder[0].isBooting()),
                "the row stops claiming it is opening once cancellation is requested");
        assertNull(onEdtReturn(() -> holder[0].session()));

        release.countDown();
        assertTrue(holder[0].awaitBoot(5_000), "the cancelled boot worker leaves");
        assertNull(onEdtReturn(() -> holder[0].session()),
                "a cancelled boot never publishes or saves a session");
        assertEquals(true, holder[0].isClosed());
    }

    private static void onEdt(Runnable body) throws Exception {
        SwingUtilities.invokeAndWait(body);
    }

    private static <T> T onEdtReturn(java.util.concurrent.Callable<T> body) throws Exception {
        Object[] box = new Object[1];
        SwingUtilities.invokeAndWait(() -> {
            try {
                box[0] = body.call();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        @SuppressWarnings("unchecked")
        T value = (T) box[0];
        return value;
    }
}
