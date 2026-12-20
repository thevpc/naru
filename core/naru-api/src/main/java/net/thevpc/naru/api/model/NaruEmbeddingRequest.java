package net.thevpc.naru.api.model;

import net.thevpc.nuts.elem.NElement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** A batched embedding request: one input per vector requested. */
public class NaruEmbeddingRequest {
    private final List<String> inputs;
    private final Integer dimensions;
    private final Map<String, NElement> env;

    public NaruEmbeddingRequest(List<String> inputs) {
        this(inputs, null);
    }

    public NaruEmbeddingRequest(List<String> inputs, Integer dimensions) {
        this(inputs, dimensions, Collections.emptyMap());
    }

    public NaruEmbeddingRequest(List<String> inputs, Integer dimensions, Map<String, NElement> env) {
        this.inputs = inputs == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(inputs));
        this.dimensions = dimensions;
        this.env = env == null ? Collections.emptyMap() : Collections.unmodifiableMap(env);
    }

    public List<String> inputs() {
        return inputs;
    }

    /** Optional requested vector dimension. */
    public Integer dimensions() {
        return dimensions;
    }

    public Map<String, NElement> env() {
        return env;
    }
}
