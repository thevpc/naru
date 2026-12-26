package net.thevpc.naru.api.model;

import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.util.NIllegalStateException;

/** A provider failure that may succeed on another model in a configured fallback chain. */
public class NaruModelRetryableException extends NIllegalStateException {
    public NaruModelRetryableException(NMsg message) {
        super(message);
    }

    public NaruModelRetryableException(String message) {
        super(NMsg.ofC("%s", message));
    }
}
