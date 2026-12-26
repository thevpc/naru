package net.thevpc.naru.ext.budget;

/** Current usage against one configured cap. */
public record NaruBudgetCapStatus(NaruBudgetCap cap, long usedTokens) {
    public long limitTokens() { return cap.maxTokens(); }
    public long remainingTokens() { return Math.max(0, limitTokens() - usedTokens); }
    public double ratio() { return limitTokens() <= 0 ? 1.0 : (double) usedTokens / limitTokens(); }
    public boolean warning() { return usedTokens * 100L >= limitTokens() * cap.warnPercent(); }
    public boolean exceeded() { return usedTokens >= limitTokens(); }
}
