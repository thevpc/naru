package net.thevpc.naru.ext.tools.fs;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.registry.NaruSessionExtension;

/** Releases persistent language-server processes when a session terminates. */
public class LspSessionExtension implements NaruSessionExtension {
    private NaruSession session;

    @Override
    public String name() {
        return "lsp";
    }

    @Override
    public int order() {
        return 950;
    }

    @Override
    public void open(NaruSession session) {
        this.session = session;
    }

    @Override
    public void close() {
        LspDiagnostics.closeSession(session);
        session = null;
    }
}
