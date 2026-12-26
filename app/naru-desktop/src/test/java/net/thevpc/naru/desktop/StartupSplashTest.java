package net.thevpc.naru.desktop;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.GraphicsEnvironment;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertNotNull;

class StartupSplashTest {

    @Test
    void splashShowsAndClosesIdempotentlyWhenADisplayExists() throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(),
                "the splash needs a display to create its window");
        AtomicReference<StartupSplash> shown = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> shown.set(StartupSplash.show()));
        assertNotNull(shown.get());
        SwingUtilities.invokeAndWait(() -> {
            shown.get().close();
            shown.get().close();
        });
    }
}
