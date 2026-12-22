package net.thevpc.naru.api.model;

/**
 * Response from a {@link NaruModelProvider} chat call.
 */
public class NaruResponse {

    private NaruMessage message;
    private boolean done;
    private String stopReason;
    /** Total tokens used (prompt + completion), -1 if not reported */
    private int totalTokens = -1;
    private int promptTokens = -1;
    private int evalTokens = -1;
    /**
     * Input tokens billed at the cache-write rate (Anthropic's cache creation).
     * -1 if the provider does not report cache accounting; 0 when the provider
     * reports cache accounting but has no cache-write class (OpenAI, Gemini).
     *
     * <p>These are a breakdown <em>of</em> {@code promptTokens}, not an addition
     * to it.
     */
    private int cacheWriteTokens = -1;
    /**
     * Input tokens billed at the discounted cache-read rate because they were
     * served from a cache hit. -1 if the provider does not report cache
     * accounting.
     *
     * <p>These are a breakdown <em>of</em> {@code promptTokens}, not an
     * addition to it: a cache-read token was also an input token. Cost models
     * must subtract them (and {@link #cacheWriteTokens}) from the input total
     * before pricing, or they will double-count the discount as if it were extra
     * spend.
     */
    private int cacheReadTokens = -1;
    /** Token log-probabilities when the request asked for them; never fabricated when absent. */
    private java.util.List<Double> logprobs = new java.util.ArrayList<>();
    /**
     * Reasoning tokens reported by the provider ({@code reasoning_tokens},
     * {@code thoughtsTokenCount}, {@code thinking_tokens}), or -1 when it reports
     * none. This is a breakdown of {@code evalTokens} where the provider folds it
     * in; the hook exists so metering can split THINKING from OUTPUT without
     * changing the streaming parser.
     */
    private int thinkingTokens = -1;

    public java.util.List<Double> getLogprobs() {
        return logprobs;
    }

    public NaruResponse setLogprobs(java.util.List<Double> logprobs) {
        this.logprobs = logprobs == null ? new java.util.ArrayList<>() : new java.util.ArrayList<>(logprobs);
        return this;
    }

    public NaruResponse() {}

    public NaruResponse(NaruMessage message, boolean done) {
        this.message = message;
        this.done = done;
    }

    public NaruResponse(NaruMessage message, boolean done, String stopReason, int totalTokens, int promptTokens, int evalTokens) {
        this.message = message;
        this.done = done;
        this.stopReason = stopReason;
        this.totalTokens = totalTokens;
        this.promptTokens = promptTokens;
        this.evalTokens = evalTokens;
    }

    public NaruMessage getMessage() { return message; }
    public void setMessage(NaruMessage message) { this.message = message; }

    public boolean isDone() { return done; }
    public void setDone(boolean done) { this.done = done; }

    public String getStopReason() { return stopReason; }
    public void setStopReason(String stopReason) { this.stopReason = stopReason; }

    public int getTotalTokens() { return totalTokens; }
    public void setTotalTokens(int totalTokens) { this.totalTokens = totalTokens; }

    public boolean hasToolCalls() {
        return message != null && message.hasToolCalls();
    }

    public int getPromptTokens() {
        return promptTokens;
    }

    public NaruResponse setPromptTokens(int promptTokens) {
        this.promptTokens = promptTokens;
        return this;
    }

    public int getEvalTokens() {
        return evalTokens;
    }

    public NaruResponse setEvalTokens(int evalTokens) {
        this.evalTokens = evalTokens;
        return this;
    }

    public int getCacheWriteTokens() {
        return cacheWriteTokens;
    }

    public NaruResponse setCacheWriteTokens(int cacheWriteTokens) {
        this.cacheWriteTokens = cacheWriteTokens;
        return this;
    }

    public int getCacheReadTokens() {
        return cacheReadTokens;
    }

    public NaruResponse setCacheReadTokens(int cacheReadTokens) {
        this.cacheReadTokens = cacheReadTokens;
        return this;
    }

    public int getThinkingTokens() {
        return thinkingTokens;
    }

    public NaruResponse setThinkingTokens(int thinkingTokens) {
        this.thinkingTokens = thinkingTokens;
        return this;
    }

    /**
     * Whether the provider gave a cache breakdown at all. Callers must not
     * assume zero when this is false: "not reported" and "reported as zero"
     * mean very different things for cost.
     */
    public boolean hasCacheAccounting() {
        return cacheReadTokens >= 0 || cacheWriteTokens >= 0;
    }
}
