package net.thevpc.naru.api.registry;

import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NToElement;

/**
 * Why a model provider did not contribute models to the catalog, or lost all
 * of them while filtering. Surfaced by {@code /model list} and
 * {@code /model registered} so an empty catalog has an actionable cause
 * instead of a silent omission.
 */
public final class NaruModelDiscoveryIssue implements NToElement {

    public enum Kind {
        UNAVAILABLE,
        DISABLED,
        FAILED,
        EMPTY,
        FILTERED
    }

    private final String provider;
    private final Kind kind;
    private final String message;

    public NaruModelDiscoveryIssue(String provider, Kind kind, String message) {
        this.provider = provider == null ? "" : provider;
        this.kind = kind == null ? Kind.FAILED : kind;
        this.message = message == null || message.isBlank() ? kind.name().toLowerCase() : message;
    }

    public String provider() {
        return provider;
    }

    public Kind kind() {
        return kind;
    }

    public String message() {
        return message;
    }

    /** Human line: provider, category and cause. */
    public String describe() {
        return provider + " [" + kind.name().toLowerCase() + "]: " + message;
    }

    @Override
    public NElement toElement() {
        return NElement.ofObjectBuilder()
                .set("provider", provider)
                .set("kind", kind.name())
                .set("message", message)
                .build();
    }

    @Override
    public String toString() {
        return describe();
    }
}
