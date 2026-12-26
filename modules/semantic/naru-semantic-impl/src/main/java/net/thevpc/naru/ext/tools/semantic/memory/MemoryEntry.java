package net.thevpc.naru.ext.tools.semantic.memory;

import java.time.Instant;

public final class MemoryEntry {
    private final String id;
    private final String text;
    private final String source;
    private final Instant createdAt;

    public MemoryEntry(String id, String text, String source, Instant createdAt) {
        this.id = id;
        this.text = text;
        this.source = source == null ? "" : source;
        this.createdAt = createdAt == null ? Instant.now() : createdAt;
    }

    public String id() { return id; }
    public String text() { return text; }
    public String source() { return source; }
    public Instant createdAt() { return createdAt; }
}
