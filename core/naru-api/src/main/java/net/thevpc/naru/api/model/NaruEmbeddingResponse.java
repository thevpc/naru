package net.thevpc.naru.api.model;

/** One embedding response: one vector per input, dimension and model recorded. */
public class NaruEmbeddingResponse {
    private final double[][] vectors;
    private final Integer dimension;
    private final String model;
    private final int promptTokens;
    private final int totalTokens;

    public NaruEmbeddingResponse(double[][] vectors, Integer dimension, String model, int promptTokens, int totalTokens) {
        this.vectors = vectors == null ? new double[0][] : vectors;
        this.dimension = dimension;
        this.model = model;
        this.promptTokens = promptTokens;
        this.totalTokens = totalTokens;
    }

    public double[][] vectors() {
        return vectors;
    }

    public Integer dimension() {
        return dimension;
    }

    public String model() {
        return model;
    }

    public int promptTokens() {
        return promptTokens;
    }

    public int totalTokens() {
        return totalTokens;
    }
}
