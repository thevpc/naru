package net.thevpc.naru.desktop.ui;

import java.util.Locale;

/**
 * A mark for a model provider, for the picker rows and the button that opens it.
 *
 * <p>The engine describes a model by key — {@code ollama/qwen2.5-coder:7b} — which is precise and
 * unreadable at a glance in a list of two hundred of them. A provider glyph gives the eye something
 * to sort by before it reads. It carries no colour: hue in this application means state, and a
 * provider is not a state.
 */
public final class ModelIcons {

    /**
     * Providers whose name is long enough, or whose mark is well known enough, to be worth a glyph.
     *
     * <p>Every mark here is a plain geometric or dingbat code point: an emoji (a llama for Ollama, a
     * whale for DeepSeek) is a colour picture from a font this application does not have, and on
     * those machines it paints as nothing at all, which leaves a button whose mark silently vanished.
     */
    private static java.util.Map<String, String> named() {
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        // Text monograms rather than pictographs: they paint with the theme's ink, never as a
        // colour emoji the font had to supply.
        m.put("ollama", "O");
        m.put("llamacpp", "L");
        m.put("llama-cpp", "L");
        m.put("llama.cpp", "L");
        m.put("colibri", "C");
        m.put("openai", "AI");
        m.put("anthropic", "A");
        m.put("gemini", "G");
        m.put("google", "G");
        m.put("deepseek", "D");
        m.put("mistral", "M");
        m.put("grok", "X");
        m.put("cohere", "Co");
        m.put("azure", "Az");
        m.put("localai", "La");
        m.put("localgpt", "Lg");
        m.put("lmstudio", "Ls");
        m.put("nvidia", "N");
        m.put("voyage", "V");
        m.put("sagemaker", "Sm");
        m.put("bedrock", "B");
        m.put("groq", "Q");
        return m;
    }

    private static java.util.Map<String, String> glyphs;

    private ModelIcons() {
    }

    /**
     * The mark for {@code provider}: its known glyph, or its first letter when the provider is one
     * this build has no mark for. Never empty — a row without a leading mark would sit out of line
     * with the rows that have one.
     */
    public static String glyph(String provider) {
        if (glyphs == null) {
            glyphs = named();
        }
        if (provider == null || provider.isBlank()) {
            return "-";
        }
        String key = provider.toLowerCase(Locale.ROOT);
        String known = glyphs.get(key);
        if (known == null) {
            for (java.util.Map.Entry<String, String> e : glyphs.entrySet()) {
                if (key.contains(e.getKey()) || e.getKey().contains(key)) {
                    known = e.getValue();
                    break;
                }
            }
        }
        return known != null ? known : Character.toString(Character.toUpperCase(key.charAt(0)));
    }

    /**
     * The button's text: a mark and a model name, no provider. The key belongs in the tooltip — at
     * the largest interface size the row also holds the mode, the thinking box and Send, and a
     * {@code provider/model:tag} does not fit beside them.
     */
    /**
     * The hue that best identifies {@code provider}: a brand-ish colour for the
     * well-known ones, the interface accent otherwise. Used to tint the provider
     * glyph so a row can be picked out by colour as well as by shape.
     */
    public static java.awt.Color color(String provider) {
        if (provider == null || provider.isBlank()) return UiTheme.textMuted();
        String key = provider.toLowerCase(java.util.Locale.ROOT);
        if (key.contains("ollama") || key.contains("llama") || key.contains("local") || key.contains("colibri") || key.contains("lmstudio"))
            return UiTheme.success();
        if (key.contains("openai") || key.contains("azure") || key.contains("gemini") || key.contains("google") || key.contains("groq"))
            return UiTheme.accent();
        if (key.contains("anthropic") || key.contains("mistral") || key.contains("grok"))
            return UiTheme.warning();
        if (key.contains("deepseek"))
            return UiTheme.info();
        return UiTheme.textMuted();
    }

    public static java.awt.Color glyphColor(String provider) { return color(provider); }
    public static java.awt.Color iconColor(String provider) { return color(provider); }
    public static java.awt.Color colorFor(String provider) { return color(provider); }
    public static String colorHex(String provider) {
        java.awt.Color c = color(provider);
        return String.format(java.util.Locale.ROOT, "#%02x%02x%02x", c.getRed(), c.getGreen(), c.getBlue());
    }

    public static String buttonLabel(String provider, String model, int maxNameChars) {
        String mark = glyph(provider);
        // an invitation, not a state: the chip is the button that fixes it
        String name = model == null || model.isBlank() ? "Choose model" : model;
        if (name.length() > maxNameChars) {
            name = name.substring(0, Math.max(4, maxNameChars - 1)) + "…";
        }
        return mark + " " + name;
    }
}
