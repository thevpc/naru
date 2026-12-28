package net.thevpc.naru.api.agent;

import java.util.List;

/** One input submitted to a session handle. */
public record NaruInput(String text, String requestId, String idempotencyKey, List<String> images) {
    public NaruInput {
        images = images == null ? List.of() : List.copyOf(images);
    }

    public NaruInput(String text, String requestId, String idempotencyKey) {
        this(text, requestId, idempotencyKey, List.of());
    }

    public static NaruInput of(String text) {
        return new NaruInput(text, null, null, List.of());
    }

    public static NaruInput of(String text, List<String> images) {
        return new NaruInput(text, null, null, images);
    }

    public NaruInput requestId(String value) {
        return new NaruInput(text, value, idempotencyKey, images);
    }

    public NaruInput idempotencyKey(String value) {
        return new NaruInput(text, requestId, value, images);
    }

    public NaruInput images(List<String> value) {
        return new NaruInput(text, requestId, idempotencyKey, value);
    }

    public boolean hasImages() {
        return images != null && !images.isEmpty();
    }
}
