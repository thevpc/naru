package net.thevpc.naru.ext.tools.sh;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.registry.NaruSessionExtension;

/** Terminates background shell jobs and removes their temporary logs when a session ends. */
public class ShellSessionExtension implements NaruSessionExtension {
    private NaruSession session;

    @Override
    public String name() {
        return "shell-jobs";
    }

    @Override
    public int order() {
        return 940;
    }

    @Override
    public void open(NaruSession session) {
        this.session = session;
    }

    @Override
    public void close() {
        ShellJobs.closeSession(session);
        session = null;
    }
}
