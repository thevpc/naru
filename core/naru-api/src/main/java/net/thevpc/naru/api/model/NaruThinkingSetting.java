package net.thevpc.naru.api.model;

import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.util.NBlankable;
import net.thevpc.nuts.util.NIllegalArgumentException;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The portable thinking setting users, routines, config files and persistence
 * deal with.
 *
 * <p>It is deliberately NARU-owned: it never names a provider field or assumes a
 * provider's level list. The text syntax is:
 *
 * <pre>
 * default | off | auto
 * minimal | low | medium | high | max
 * budget:&lt;tokens&gt;
 * native:&lt;value&gt;
 * native:effort=&lt;value&gt;
 * native:mode=&lt;value&gt;
 * </pre>
 *
 * <p>{@code minimal..max} are ranks 1..5, not a provider vocabulary. A bare
 * number is never a setting; the {@code budget:} prefix is mandatory. Old
 * persisted bare numbers are accepted only by {@link #parseStored(String)}.
 */
public final class NaruThinkingSetting {

    public enum Form {
        DEFAULT,
        OFF,
        AUTO,
        RANK,
        BUDGET,
        NATIVE
    }

    public enum NativeKind {
        ANY,
        EFFORT,
        MODE
    }

    private static final Pattern INTEGER = Pattern.compile("[+-]?\\d+");

    public static final NaruThinkingSetting DEFAULT = new NaruThinkingSetting(Form.DEFAULT, null, 0, null, NativeKind.ANY);
    public static final NaruThinkingSetting OFF = new NaruThinkingSetting(Form.OFF, null, 0, null, NativeKind.ANY);
    public static final NaruThinkingSetting AUTO = new NaruThinkingSetting(Form.AUTO, null, 0, null, NativeKind.ANY);

    private final Form form;
    private final NaruThinkingRank rank;
    private final int budget;
    private final String nativeValue;
    private final NativeKind nativeKind;

    private NaruThinkingSetting(Form form, NaruThinkingRank rank, int budget,
                                String nativeValue, NativeKind nativeKind) {
        this.form = form;
        this.rank = rank;
        this.budget = budget;
        this.nativeValue = nativeValue;
        this.nativeKind = nativeKind == null ? NativeKind.ANY : nativeKind;
    }

    public static NaruThinkingSetting defaults() {
        return DEFAULT;
    }

    public static NaruThinkingSetting off() {
        return OFF;
    }

    public static NaruThinkingSetting auto() {
        return AUTO;
    }

    public static NaruThinkingSetting rank(NaruThinkingRank rank) {
        if (rank == null) {
            throw new NIllegalArgumentException(NMsg.ofC("missing thinking rank"));
        }
        return new NaruThinkingSetting(Form.RANK, rank, 0, null, NativeKind.ANY);
    }

    public static NaruThinkingSetting budget(int tokens) {
        if (tokens < 0) {
            throw new NIllegalArgumentException(NMsg.ofC(
                    "a thinking budget must not be negative: %d", tokens));
        }
        return new NaruThinkingSetting(Form.BUDGET, null, tokens, null, NativeKind.ANY);
    }

    public static NaruThinkingSetting nativeValue(String value) {
        return nativeValue(NativeKind.ANY, value);
    }

    public static NaruThinkingSetting nativeValue(NativeKind kind, String value) {
        String v = NBlankable.isBlank(value) ? null : value.trim();
        if (v == null) {
            throw new NIllegalArgumentException(NMsg.ofC("native thinking value must not be blank"));
        }
        return new NaruThinkingSetting(Form.NATIVE, null, 0, v, kind);
    }

    public static NaruThinkingSetting parse(String text) {
        if (NBlankable.isBlank(text)) {
            throw new IllegalArgumentException(validForms());
        }
        String s = text.trim();
        String lower = s.toLowerCase(Locale.ROOT);
        switch (lower) {
            case "default":
                return DEFAULT;
            case "off":
                return OFF;
            case "auto":
                return AUTO;
            default:
                break;
        }
        NaruThinkingRank rank = NaruThinkingRank.parse(s);
        if (rank != null) {
            return rank(rank);
        }
        if (lower.startsWith("budget:")) {
            String number = s.substring("budget:".length()).trim();
            if (!INTEGER.matcher(number).matches()) {
                throw new IllegalArgumentException(
                        "budget needs an integer like budget:8192; " + validForms());
            }
            try {
                return budget(Integer.parseInt(number));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("budget is out of range: " + number);
            }
        }
        if (lower.startsWith("native:")) {
            String rest = s.substring("native:".length()).trim();
            String rl = rest.toLowerCase(Locale.ROOT);
            if (rl.startsWith("effort=")) {
                return nativeValue(NativeKind.EFFORT, rest.substring("effort=".length()));
            }
            if (rl.startsWith("mode=")) {
                return nativeValue(NativeKind.MODE, rest.substring("mode=".length()));
            }
            return nativeValue(NativeKind.ANY, rest);
        }
        if (INTEGER.matcher(s).matches()) {
            throw new IllegalArgumentException(
                    "a bare number is ambiguous; write budget:" + s + ". " + validForms());
        }
        throw new IllegalArgumentException("unknown thinking value '" + s + "'. " + validForms());
    }

    /**
     * Reads a value from storage, including shapes from the first
     * implementation: a bare number becomes a budget, {@code on} becomes
     * {@code auto}, and an unknown name is returned as {@code default} with the
     * warning in {@link Stored#warning()}.
     */
    public static Stored parseStored(String text) {
        if (NBlankable.isBlank(text)) {
            return new Stored(DEFAULT, null);
        }
        String s = text.trim();
        if ("on".equalsIgnoreCase(s) || "true".equalsIgnoreCase(s)) {
            return new Stored(AUTO, null);
        }
        if ("false".equalsIgnoreCase(s)) {
            return new Stored(OFF, null);
        }
        if (INTEGER.matcher(s).matches()) {
            try {
                return new Stored(budget(Integer.parseInt(s)), null);
            } catch (RuntimeException e) {
                return new Stored(DEFAULT, "stored thinking budget '" + s
                        + "' is out of range; using default");
            }
        }
        try {
            return new Stored(parse(s), null);
        } catch (RuntimeException e) {
            return new Stored(DEFAULT, "stored thinking value '" + s
                    + "' is not understood; using default");
        }
    }

    public record Stored(NaruThinkingSetting setting, String warning) {
    }

    public String format() {
        switch (form) {
            case DEFAULT:
                return "default";
            case OFF:
                return "off";
            case AUTO:
                return "auto";
            case RANK:
                return rank.wireName();
            case BUDGET:
                return "budget:" + budget;
            case NATIVE:
                switch (nativeKind) {
                    case EFFORT:
                        return "native:effort=" + nativeValue;
                    case MODE:
                        return "native:mode=" + nativeValue;
                    default:
                        return "native:" + nativeValue;
                }
            default:
                return "default";
        }
    }

    public Form form() {
        return form;
    }

    public NaruThinkingRank rank() {
        return rank;
    }

    public int budget() {
        return budget;
    }

    public String nativeValue() {
        return nativeValue;
    }

    public NativeKind nativeKind() {
        return nativeKind;
    }

    public boolean isDefault() {
        return form == Form.DEFAULT;
    }

    public boolean isOff() {
        return form == Form.OFF;
    }

    public boolean isAuto() {
        return form == Form.AUTO;
    }

    public boolean isRank() {
        return form == Form.RANK;
    }

    public boolean isBudget() {
        return form == Form.BUDGET;
    }

    public boolean isNative() {
        return form == Form.NATIVE;
    }

    public static String validForms() {
        return "valid forms: default, off, auto, minimal, low, medium, high, max, "
                + "budget:<tokens>, native:<value>, native:effort=<value>, native:mode=<value>";
    }

    @Override
    public String toString() {
        return format();
    }

    @Override
    public boolean equals(Object o) {
        if (o == null || getClass() != o.getClass()) return false;
        NaruThinkingSetting that = (NaruThinkingSetting) o;
        return budget == that.budget && form == that.form && rank == that.rank
                && nativeKind == that.nativeKind && Objects.equals(nativeValue, that.nativeValue);
    }

    @Override
    public int hashCode() {
        return Objects.hash(form, rank, budget, nativeValue, nativeKind);
    }
}
