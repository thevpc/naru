package net.thevpc.naru.api.model;

import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.util.NBlankable;
import net.thevpc.nuts.util.NIllegalArgumentException;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.util.NStringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * One parameter a provider extension declares beyond the core registration vocabulary.
 *
 * <p>Core fields live in {@link NaruRegistrationFields}; provider-specific knobs (llama.cpp's
 * {@code bin}, OpenRouter's {@code xTitle}, ...) are declared here by
 * {@link NaruModelProvider#paramDeclarations()}. The declaration is the one source the store, the
 * command line and the desktop form read: its canonical key is what is written, its aliases fold on
 * read, its secret flag decides public/private storage and masking, its kind drives parsing and
 * validation, and its label/description/suggestions drive presentation.
 *
 * <p>Declarations are type-level metadata, not part of a registration's stored value: a provider
 * may grow or relabel a knob without rewriting any file.
 */
public record NaruModelParamDeclaration(
        String key,
        String label,
        String description,
        NaruRegistrationFields.Kind kind,
        boolean secret,
        List<String> aliases,
        List<String> suggestedValues) {

    public NaruModelParamDeclaration {
        key = NStringUtils.stripToNull(key);
        if (key == null) {
            throw new NIllegalArgumentException(NMsg.ofC("model parameter declaration needs a key"));
        }
        label = NBlankable.isBlank(label) ? key : label.trim();
        description = description == null ? "" : description.trim();
        kind = kind == null ? NaruRegistrationFields.Kind.TEXT : kind;
        aliases = normalizeWords(aliases);
        suggestedValues = normalizeWords(suggestedValues);
    }

    private static List<String> normalizeWords(List<String> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String v : values) {
            if (v == null) {
                continue;
            }
            String s = v.trim();
            if (!s.isEmpty() && out.stream().noneMatch(x -> x.equalsIgnoreCase(s))) {
                out.add(s);
            }
        }
        return Collections.unmodifiableList(out);
    }

    /** A declaration whose label is its canonical key. */
    public static NaruModelParamDeclaration of(String key, String description,
                                              NaruRegistrationFields.Kind kind) {
        return new NaruModelParamDeclaration(key, key, description, kind, false, List.of(), List.of());
    }

    /** A declaration with an explicit human label. */
    public static NaruModelParamDeclaration of(String key, String label, String description,
                                              NaruRegistrationFields.Kind kind) {
        return new NaruModelParamDeclaration(key, label, description, kind, false, List.of(), List.of());
    }

    public NaruModelParamDeclaration withLabel(String value) {
        return new NaruModelParamDeclaration(key, value, description, kind, secret, aliases, suggestedValues);
    }

    public NaruModelParamDeclaration withDescription(String value) {
        return new NaruModelParamDeclaration(key, label, value, kind, secret, aliases, suggestedValues);
    }

    public NaruModelParamDeclaration withSecret(boolean value) {
        return new NaruModelParamDeclaration(key, label, description, kind, value, aliases, suggestedValues);
    }

    public NaruModelParamDeclaration withAliases(String... values) {
        return new NaruModelParamDeclaration(key, label, description, kind, secret,
                values == null ? List.of() : List.of(values), suggestedValues);
    }

    public NaruModelParamDeclaration withSuggestedValues(String... values) {
        return new NaruModelParamDeclaration(key, label, description, kind, secret, aliases,
                values == null ? List.of() : List.of(values));
    }

    /** A literal value goes to the private file and masks wherever it prints. */
    public boolean isSecret() {
        return secret;
    }

    /** The canonical spelling of {@code anyName}, or null when this declaration does not name it. */
    public String canonicalize(String anyName) {
        if (anyName == null) {
            return null;
        }
        String n = anyName.trim();
        if (n.isEmpty()) {
            return null;
        }
        if (key.equalsIgnoreCase(n)) {
            return key;
        }
        for (String a : aliases) {
            if (a.equalsIgnoreCase(n)) {
                return key;
            }
        }
        return null;
    }

    /** True when {@code anyName} is the canonical key or one of its aliases, ignoring case. */
    public boolean matches(String anyName) {
        return canonicalize(anyName) != null;
    }

    /**
     * The stored value in its declared shape. Invalid text is left untouched so a reader never
     * silently drops a hand-edited knob; writers validate with {@link #accepts(NElement)} first.
     */
    public NElement normalize(NElement stored) {
        if (stored == null || stored.isNull()) {
            return null;
        }
        Object parsed = NaruRegistrationFields.parseValue(stored, kind);
        return parsed == null ? stored : NaruRegistrationFields.renderValue(parsed, kind);
    }

    /** True when the non-null element can be read as this declaration's kind. */
    public boolean accepts(NElement stored) {
        if (stored == null || stored.isNull()) {
            return true;
        }
        return NaruRegistrationFields.parseValue(stored, kind) != null;
    }

    /** The value as typed, or null when it cannot be read as this declaration's kind. */
    public Object parse(NElement stored) {
        return stored == null || stored.isNull() ? null : NaruRegistrationFields.parseValue(stored, kind);
    }
}
