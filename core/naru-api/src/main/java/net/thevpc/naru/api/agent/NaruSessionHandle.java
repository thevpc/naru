package net.thevpc.naru.api.agent;

/** Lazy, backend-facing access to a persisted conversation. */
public interface NaruSessionHandle extends AutoCloseable {
    String id();
    NaruTurn submit(NaruInput input);

    /**
     * Activates and starts the handle's live session now without submitting a turn, returning
     * the session for hosts that render session/task state before the first input. A host that
     * only needs turn submissions never has to call this. The default keeps existing custom
     * handles source-compatible and reports that eager open is unsupported.
     */
    default NaruSession openSession() {
        throw new UnsupportedOperationException("this session handle cannot be opened eagerly");
    }

    @Override default void close() { }
}
