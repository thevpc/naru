package net.thevpc.naru.api.agent;

import java.util.concurrent.CompletableFuture;

/** A submitted turn and its asynchronous outcome. */
public interface NaruTurn {
    CompletableFuture<NaruTurnResult> result();

    /**
     * Cancels the work this turn is driving. The turn completes as
     * {@link NaruTurnStatus#INTERRUPTED} (when the handle supports cancellation) rather than
     * waiting for a running model call or tool to finish naturally. Any queued turns on the
     * same live session are also interrupted because the session must be rehydrated.
     *
     * @return true when cancellation was requested for an unfinished turn
     */
    default boolean cancel() {
        return false;
    }

    /**
     * Detaches event delivery for this turn. The work itself keeps running and persists;
     * use {@link #cancel()} to stop it.
     */
    void disconnect();
}
