package net.thevpc.naru.ext.tools.web;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.task.NaruTask;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/** Keeps one live browser page per NARU session across tool calls. */
final class BrowserSessions {
    private static final Map<NaruSession, BrowserSession> SESSIONS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private BrowserSessions() {
    }

    static synchronized BrowserSession getOrCreate(NaruTask task) {
        if (task == null || task.session() == null) {
            throw new IllegalStateException("browser tools require a task session");
        }
        NaruSession session = task.session();
        BrowserSession existing = SESSIONS.get(session);
        if (existing != null) return existing;
        BrowserSession created = BrowserSession.create(task);
        SESSIONS.put(session, created);
        return created;
    }

    static synchronized void close(NaruSession session) {
        BrowserSession s = session == null ? null : SESSIONS.remove(session);
        if (s != null) s.close();
    }
}
