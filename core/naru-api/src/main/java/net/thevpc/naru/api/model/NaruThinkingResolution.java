package net.thevpc.naru.api.model;

import net.thevpc.nuts.elem.NArrayElementBuilder;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * The result of applying a portable {@link NaruThinkingSetting} to an
 * adapter-level {@link NaruThinkingCapability}.
 *
 * <p>Carries the composed neutral request (two axes), each axis's exactness,
 * warnings, and the strict-policy error if any.
 */
public final class NaruThinkingResolution {

    private final NaruThinkingSetting setting;
    private final NaruThinkingCapability capability;
    private final NaruThinkingPolicy policy;
    private final NaruThinkingRequest request;
    private final List<String> warnings;
    private final String error;
    private final List<String> notes;

    public NaruThinkingResolution(NaruThinkingSetting setting, NaruThinkingCapability capability,
                                  NaruThinkingPolicy policy, NaruThinkingRequest request,
                                  List<String> warnings, String error) {
        this(setting, capability, policy, request, warnings, error, List.of());
    }

    public NaruThinkingResolution(NaruThinkingSetting setting, NaruThinkingCapability capability,
                                  NaruThinkingPolicy policy, NaruThinkingRequest request,
                                  List<String> warnings, String error, List<String> notes) {
        this.setting = setting == null ? NaruThinkingSetting.DEFAULT : setting;
        this.capability = capability == null ? NaruThinkingCapability.none() : capability;
        this.policy = policy == null ? NaruThinkingPolicy.LENIENT : policy;
        this.request = request == null ? NaruThinkingRequest.nothing() : request;
        this.warnings = clean(warnings);
        this.error = error == null || error.isBlank() ? null : error;
        this.notes = clean(notes);
    }

    private static List<String> clean(List<String> in) {
        List<String> out = new ArrayList<>();
        if (in != null) {
            for (String s : in) {
                if (s != null && !s.isBlank()) {
                    out.add(s);
                }
            }
        }
        return Collections.unmodifiableList(out);
    }

    public NaruThinkingSetting setting() {
        return setting;
    }

    public NaruThinkingCapability capability() {
        return capability;
    }

    public NaruThinkingPolicy policy() {
        return policy;
    }

    public NaruThinkingRequest request() {
        return request;
    }

    public List<String> warnings() {
        return warnings;
    }

    public List<String> notes() {
        return notes;
    }

    public String error() {
        return error;
    }

    public boolean hasError() {
        return error != null;
    }

    public NaruThinkingExactness thinkingExactness() {
        return request.thinkingExactness();
    }

    public NaruThinkingExactness depthExactness() {
        return request.depthExactness();
    }

    public String summary() {
        StringBuilder sb = new StringBuilder();
        sb.append("requested=").append(setting.format())
                .append(", effective: ").append(request.format());
        for (String n : notes) {
            sb.append("; note: ").append(n);
        }
        if (error != null) {
            sb.append(", error=").append(error);
        }
        for (String w : warnings) {
            sb.append("; ").append(w);
        }
        return sb.toString();
    }

    public String signature() {
        return request.format() + "|" + String.join("|", warnings)
                + "|" + (error == null ? "" : error);
    }

    public NElement toElement() {
        NObjectElementBuilder b = NElement.ofObjectBuilder()
                .set("requested", setting.format())
                .set("effective", request.format())
                .set("thinking", request.thinkingFormat())
                .set("thinkingExactness", request.thinkingExactness().name())
                .set("depth", request.depthFormat())
                .set("depthExactness", request.depthExactness().name())
                .set("policy", policy.name())
                .set("reasoning", capability.reasoning().name())
                .set("thinksByDefault", capability.thinksByDefault());
        if (error != null) {
            b.set("error", error);
        }
        NArrayElementBuilder wa = NArrayElementBuilder.of();
        for (String w : warnings) {
            wa.add(w);
        }
        b.set("warnings", wa.build());
        NArrayElementBuilder na = NArrayElementBuilder.of();
        for (String n : notes) {
            na.add(n);
        }
        b.set("notes", na.build());
        return b.build();
    }

    @Override
    public String toString() {
        return summary();
    }

    @Override
    public boolean equals(Object o) {
        if (o == null || getClass() != o.getClass()) return false;
        NaruThinkingResolution that = (NaruThinkingResolution) o;
        return setting.equals(that.setting) && capability.equals(that.capability)
                && policy == that.policy && request.equals(that.request)
                && warnings.equals(that.warnings) && Objects.equals(error, that.error)
                && notes.equals(that.notes);
    }

    @Override
    public int hashCode() {
        return Objects.hash(setting, capability, policy, request, warnings, error, notes);
    }
}
