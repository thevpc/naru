package net.thevpc.naru.ext.tools.semantic.memory;

public final class MemoryMatch {
    private final MemoryEntry entry;
    private final String scope;
    private final double score;

    public MemoryMatch(MemoryEntry entry, String scope, double score) {
        this.entry = entry;
        this.scope = scope;
        this.score = score;
    }

    public MemoryEntry entry() { return entry; }
    public String scope() { return scope; }
    public double score() { return score; }
}
