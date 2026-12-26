package net.thevpc.naru.desktop.support;

import net.thevpc.naru.desktop.host.InteractionHost;
import net.thevpc.naru.desktop.host.TurnApiHost;

/**
 * Test host selection: the desktop widget suite runs against the default InteractionHost unless
 * {@code -Dnaru.desktop.host=turn} selects the NaruSessionHandle-backed TurnApiHost.
 */
public final class TestHosts {

    private TestHosts() {
    }

    public static boolean turnMode() {
        return "turn".equalsIgnoreCase(System.getProperty("naru.desktop.host", "interaction"));
    }

    public static InteractionHost newHost() {
        return turnMode() ? new TurnApiHost() : new InteractionHost();
    }
}
