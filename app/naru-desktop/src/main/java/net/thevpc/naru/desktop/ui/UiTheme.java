package net.thevpc.naru.desktop.ui;

import javax.swing.UIManager;
import java.awt.Color;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * The desktop's single visual vocabulary: the two bundled palettes (Graphite dark, Paper light),
 * the spacing/radius rhythm, and the semantic syntax roles.
 *
 * <p>Components ask for a semantic role — {@link #canvas()}, {@link #surface()},
 * {@link #textMuted()}, {@link #accent()} — instead of naming a hue. The active palette follows the
 * installed look-and-feel, and {@link net.thevpc.naru.desktop.NaruDesktop} pushes the tokens into
 * {@link UIManager} whenever the theme or "follow system" preference resolves to a new side.
 * Switching themes notifies listeners so custom-painted components can repaint without restarting.
 */
public final class UiTheme {

    /** The two sides every token is defined for. */
    public enum Mode {
        LIGHT, DARK
    }

    /**
     * One complete palette. The values are the plan's Option A (Graphite) and Option B (Paper)
     * directions; nothing outside this file chooses a surface or role hue.
     */
    public record Palette(
            String name,
            Color canvas,
            Color surface,
            Color surfaceRaised,
            Color surfaceSunken,
            Color border,
            Color borderStrong,
            Color text,
            Color textMuted,
            Color textFaint,
            Color accent,
            Color accentHover,
            Color accentPressed,
            Color accentSoft,
            Color onAccent,
            Color success,
            Color warning,
            Color danger,
            Color info,
            Color selection) {

        public Color selectableRow() {
            return selection;
        }
    }

    private static final Palette GRAPHITE = new Palette(
            "Graphite",
            color(0x0B, 0x10, 0x20),
            color(0x11, 0x18, 0x27),
            color(0x16, 0x20, 0x33),
            color(0x08, 0x0D, 0x18),
            color(0x24, 0x30, 0x44),
            color(0x33, 0x41, 0x55),
            color(0xE6, 0xED, 0xF7),
            color(0x94, 0xA3, 0xB8),
            color(0x64, 0x74, 0x8B),
            color(0x38, 0xBD, 0xF8),
            color(0x7D, 0xD3, 0xFC),
            color(0x0E, 0xA5, 0xE9),
            color(0x38, 0xBD, 0xF8, 31),
            color(0x04, 0x12, 0x1C),
            color(0x34, 0xD3, 0x99),
            color(0xFB, 0xBF, 0x24),
            color(0xF8, 0x71, 0x71),
            color(0x60, 0xA5, 0xFA),
            color(0x1A, 0x2A, 0x42));

    private static final Palette PAPER = new Palette(
            "Paper",
            color(0xF7, 0xF9, 0xFC),
            color(0xFF, 0xFF, 0xFF),
            color(0xF1, 0xF5, 0xF9),
            color(0xF1, 0xF5, 0xF9),
            color(0xE2, 0xE8, 0xF0),
            color(0xCB, 0xD5, 0xE1),
            color(0x0F, 0x17, 0x2A),
            color(0x64, 0x74, 0x8B),
            color(0x94, 0xA3, 0xB8),
            color(0x02, 0x84, 0xC7),
            color(0x03, 0x69, 0xA1),
            color(0x07, 0x59, 0x8F),
            color(0x02, 0x84, 0xC7, 20),
            color(0xFF, 0xFF, 0xFF),
            color(0x05, 0x96, 0x69),
            color(0xD9, 0x77, 0x06),
            color(0xDC, 0x26, 0x26),
            color(0x25, 0x63, 0xEB),
            color(0xE0, 0xF2, 0xFE));

    // ── spacing, radii and layout measurements from the plan ────────────────
    public static final int SPACE_1 = 4;
    public static final int SPACE_2 = 8;
    public static final int SPACE_3 = 12;
    public static final int SPACE_4 = 16;
    public static final int SPACE_5 = 24;
    public static final int SPACE_6 = 32;
    public static final int SPACE_7 = 48;
    public static final int RADIUS_CONTROL = 6;
    public static final int RADIUS_CARD = 8;
    public static final int RADIUS_PANEL = 12;
    public static final int RADIUS_PILL = 999;
    public static final int TITLE_BAR_HEIGHT = 48;
    public static final int RAIL_WIDTH = 240;
    public static final int TRANSCRIPT_MEASURE = 920;

    /** The brand cyan of the icon, independent of which side is active. */
    private static final Color BRAND = color(0x38, 0xBD, 0xF8);
    public static final Color TRANSPARENT = new Color(0, 0, 0, 0);

    private static final List<Runnable> LISTENERS = new CopyOnWriteArrayList<>();

    private UiTheme() {
    }

    public static Palette graphite() {
        return GRAPHITE;
    }

    public static Palette paper() {
        return PAPER;
    }

    public static Palette palette(Mode mode) {
        return mode == Mode.DARK ? GRAPHITE : PAPER;
    }

    /** The theme's own hue decision, following the panel surface the look-and-feel installed. */
    public static boolean isDark() {
        Color background = UIManager.getColor("Panel.background");
        if (background == null) {
            background = UIManager.getColor("control");
        }
        return background != null && relativeLuminance(background) < 0.25;
    }

    public static Mode mode() {
        return isDark() ? Mode.DARK : Mode.LIGHT;
    }

    public static Palette active() {
        return isDark() ? GRAPHITE : PAPER;
    }

    // ── semantic colour roles ────────────────────────────────────────────────

    public static Color brand() {
        return BRAND;
    }

    public static Color canvas() {
        return active().canvas();
    }

    public static Color surface() {
        return active().surface();
    }

    public static Color surfaceRaised() {
        return active().surfaceRaised();
    }

    public static Color surfaceSunken() {
        return active().surfaceSunken();
    }

    public static Color border() {
        return active().border();
    }

    public static Color borderStrong() {
        return active().borderStrong();
    }

    public static Color text() {
        return active().text();
    }

    public static Color textMuted() {
        return active().textMuted();
    }

    public static Color textFaint() {
        return active().textFaint();
    }

    public static Color accent() {
        return active().accent();
    }

    public static Color accentHover() {
        return active().accentHover();
    }

    public static Color accentPressed() {
        return active().accentPressed();
    }

    public static Color accentSoft() {
        return active().accentSoft();
    }

    public static Color onAccent() {
        return active().onAccent();
    }

    public static Color selection() {
        return active().selection();
    }

    public static Color success() {
        return active().success();
    }

    public static Color warning() {
        return active().warning();
    }

    public static Color danger() {
        return active().danger();
    }

    public static Color info() {
        return active().info();
    }

    // ── syntax roles (the one place syntax hues are chosen) ─────────────────

    public static Color syntaxComment() {
        return isDark() ? color(0x7C, 0x8A, 0x9E) : color(0x6B, 0x72, 0x80);
    }

    public static Color syntaxDirective() {
        return accent();
    }

    public static Color syntaxUnknownDirective() {
        return danger();
    }

    public static Color syntaxSubcommand() {
        return success();
    }

    public static Color syntaxOptionKey() {
        return warning();
    }

    public static Color syntaxOptionValue() {
        return isDark() ? color(0xC4, 0xB5, 0xFD) : color(0x7C, 0x3A, 0xED);
    }

    public static Color syntaxString() {
        return isDark() ? color(0xFD, 0xBA, 0x74) : color(0xC2, 0x41, 0x0C);
    }

    public static Color syntaxNumber() {
        return success();
    }

    public static Color syntaxPath() {
        return isDark() ? color(0x7D, 0xD3, 0xFC) : color(0x03, 0x69, 0xA1);
    }

    public static Color syntaxHeading(int level) {
        Color base = switch (Math.max(1, Math.min(6, level))) {
            case 1 -> color(0x4E, 0xA6, 0xFF);
            case 2 -> color(0x2F, 0xBD, 0xBD);
            case 3 -> color(0x6F, 0xBF, 0x4A);
            case 4 -> color(0xD6, 0xA5, 0x4A);
            case 5 -> color(0xD0, 0x7A, 0xB5);
            default -> color(0x8A, 0x8A, 0x8A);
        };
        return UiPalette.readable(base);
    }

    public static Color syntaxInlineCode() {
        return UiPalette.readable(color(0xC5, 0x8A, 0x3D));
    }

    public static Color syntaxListMarker() {
        return UiPalette.readable(color(0xC9, 0xA2, 0x27));
    }

    public static Color syntaxHtmlTag() {
        return UiPalette.readable(color(0x2F, 0xBD, 0xBD));
    }

    public static Color syntaxHtmlAttribute() {
        return UiPalette.readable(color(0xD6, 0xA5, 0x4A));
    }

    public static Color syntaxHtmlValue() {
        return UiPalette.readable(color(0x6F, 0xBF, 0x4A));
    }

    public static Color syntaxSearchMark() {
        return UiPalette.readable(color(0xFF, 0xDC, 0x64));
    }

    /** The 16 ANSI terminal colours, kept with the theme tokens rather than in the renderer. */
    public static Color[] ansiPalette() {
        return new Color[]{
                new Color(0x00, 0x00, 0x00), new Color(0xCD, 0x00, 0x00),
                new Color(0x00, 0xCD, 0x00), new Color(0xCD, 0xCD, 0x00),
                new Color(0x00, 0x00, 0xEE), new Color(0xCD, 0x00, 0xCD),
                new Color(0x00, 0xCD, 0xCD), new Color(0xE5, 0xE5, 0xE5),
                new Color(0x7F, 0x7F, 0x7F), new Color(0xFF, 0x00, 0x00),
                new Color(0x00, 0xFF, 0x00), new Color(0xFF, 0xFF, 0x00),
                new Color(0x5C, 0x5C, 0xFF), new Color(0xFF, 0x00, 0xFF),
                new Color(0x00, 0xFF, 0xFF), new Color(0xFF, 0xFF, 0xFF)};
    }

    // ── startup splash tokens ────────────────────────────────────────────────

    public static Color splashTop() {
        return color(0x0D, 0x15, 0x23);
    }

    public static Color splashBottom() {
        return color(0x0B, 0x3D, 0x60);
    }

    public static Color splashMuted() {
        return color(0xB4, 0xCD, 0xE0);
    }

    public static Color splashFaint() {
        return color(0x78, 0xA0, 0xBE);
    }

    public static Color splashBorder() {
        return color(0x2A, 0x4A, 0x66);
    }

    // ── type, shape and measure helpers ─────────────────────────────────────

    /** One type size from the six-rung ladder; every component reads ratios through {@link UiFonts}. */
    public static int space(int rung) {
        return switch (rung) {
            case 1 -> SPACE_1;
            case 2 -> SPACE_2;
            case 3 -> SPACE_3;
            case 4 -> SPACE_4;
            case 5 -> SPACE_5;
            case 6 -> SPACE_6;
            default -> SPACE_7;
        };
    }

    public static boolean reduceMotion() {
        try {
            return net.thevpc.naru.desktop.NaruDesktop.reduceMotion();
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    // ── theme installation and listeners ────────────────────────────────────

    /**
     * Push the palette and shared control geometry into {@link UIManager}. Called after a look and
     * feel is installed, before any frame is built and again on every theme switch.
     */
    public static void installIntoUIManager(Mode mode) {
        Palette p = palette(mode);
        UIManager.put("Panel.background", p.canvas());
        UIManager.put("Viewport.background", p.canvas());
        UIManager.put("ScrollPane.background", p.canvas());
        UIManager.put("Component.accentColor", p.accent());
        UIManager.put("Component.focusColor", p.accent());
        UIManager.put("Component.focusWidth", 1);
        UIManager.put("Component.innerFocusWidth", 2);
        UIManager.put("Component.borderColor", p.border());
        UIManager.put("Component.disabledBorderColor", p.border());
        UIManager.put("Component.focusedBorderColor", p.accent());
        UIManager.put("Separator.foreground", p.border());
        UIManager.put("Label.foreground", p.text());
        UIManager.put("Label.disabledForeground", p.textFaint());
        UIManager.put("List.background", p.surface());
        UIManager.put("List.foreground", p.text());
        UIManager.put("List.selectionBackground", p.selection());
        UIManager.put("List.selectionForeground", p.text());
        UIManager.put("TextArea.background", p.surfaceSunken());
        UIManager.put("TextArea.foreground", p.text());
        UIManager.put("TextArea.caretForeground", p.text());
        UIManager.put("TextPane.background", p.surfaceSunken());
        UIManager.put("TextPane.foreground", p.text());
        UIManager.put("TextField.background", p.surfaceSunken());
        UIManager.put("TextField.foreground", p.text());
        UIManager.put("TextField.placeholderForeground", p.textFaint());
        UIManager.put("TextField.caretForeground", p.text());
        UIManager.put("Button.background", p.surfaceRaised());
        UIManager.put("Button.foreground", p.text());
        UIManager.put("Button.hoverBackground", p.selection());
        UIManager.put("Button.default.background", p.accent());
        UIManager.put("Button.default.foreground", p.onAccent());
        UIManager.put("Button.default.hoverBackground", p.accentHover());
        UIManager.put("Button.default.pressedBackground", p.accentPressed());
        UIManager.put("TabbedPane.background", p.surface());
        UIManager.put("TabbedPane.foreground", p.text());
        UIManager.put("TabbedPane.selectedBackground", p.surface());
        UIManager.put("TabbedPane.underlineColor", p.accent());
        UIManager.put("TabbedPane.hoverColor", p.surfaceRaised());
        UIManager.put("TabbedPane.tabSelectionHeight", 3);
        UIManager.put("MenuBar.background", p.surface());
        UIManager.put("MenuBar.foreground", p.text());
        UIManager.put("Menu.background", p.surface());
        UIManager.put("Menu.foreground", p.text());
        UIManager.put("MenuItem.background", p.surfaceRaised());
        UIManager.put("MenuItem.foreground", p.text());
        UIManager.put("PopupMenu.background", p.surfaceRaised());
        UIManager.put("PopupMenu.foreground", p.text());
        UIManager.put("ToolTip.background", p.surfaceRaised());
        UIManager.put("ToolTip.foreground", p.text());
        UIManager.put("OptionPane.background", p.surface());
        UIManager.put("OptionPane.messageForeground", p.text());
        UIManager.put("ProgressBar.background", p.surfaceSunken());
        UIManager.put("ProgressBar.foreground", p.accent());
        UIManager.put("ScrollBar.track", p.canvas());
        UIManager.put("ScrollBar.thumb", p.borderStrong());
        UIManager.put("ScrollBar.hoverThumbColor", p.textFaint());
        UIManager.put("Tree.background", p.surface());
        UIManager.put("Tree.foreground", p.text());
        UIManager.put("Table.background", p.surface());
        UIManager.put("Table.foreground", p.text());
        UIManager.put("Table.gridColor", p.border());
        UIManager.put("Button.arc", RADIUS_CONTROL);
        UIManager.put("Component.arc", RADIUS_PANEL);
        UIManager.put("TextComponent.arc", RADIUS_PANEL);
        UIManager.put("ScrollBar.trackArc", RADIUS_PILL);
        UIManager.put("ScrollBar.thumbArc", RADIUS_PILL);
    }

    public static void addListener(Runnable listener) {
        if (listener != null && !LISTENERS.contains(listener)) {
            LISTENERS.add(listener);
        }
    }

    public static void removeListener(Runnable listener) {
        LISTENERS.remove(listener);
    }

    /** Notify every open surface that the palette changed; custom painters repaint. */
    public static void fireChanged() {
        for (Runnable listener : LISTENERS) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
                // one stale pane must not leave the rest of the window on the old palette
            }
        }
    }

    // ── colour math ──────────────────────────────────────────────────────────

    /** WCAG relative luminance in the 0..1 range. */
    public static double relativeLuminance(Color color) {
        double r = channel(color.getRed() / 255.0);
        double g = channel(color.getGreen() / 255.0);
        double b = channel(color.getBlue() / 255.0);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double channel(double value) {
        return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }

    /** WCAG contrast ratio, always >= 1. */
    public static double contrast(Color a, Color b) {
        double la = relativeLuminance(a);
        double lb = relativeLuminance(b);
        double lighter = Math.max(la, lb);
        double darker = Math.min(la, lb);
        return (lighter + 0.05) / (darker + 0.05);
    }

    public static boolean meetsAA(Color foreground, Color background) {
        return contrast(foreground, background) >= 4.5;
    }

    /**
     * Whether the host's desktop prefers a dark appearance when "Follow system" is selected. A
     * system property or environment override makes this deterministic for a tests or a launcher.
     */
    public static boolean systemPrefersDark() {
        String forced = System.getProperty("naru.desktop.systemDark");
        if (forced != null && !forced.isBlank()) {
            return Boolean.parseBoolean(forced.trim());
        }
        String env = System.getenv("NARU_DESKTOP_THEME");
        if (env != null) {
            String value = env.trim().toLowerCase(Locale.ROOT);
            if (value.equals("dark") || value.equals("graphite")) {
                return true;
            }
            if (value.equals("light") || value.equals("paper")) {
                return false;
            }
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        try {
            if (os.contains("mac")) {
                String out = run("defaults", "read", "-g", "AppleInterfaceStyle");
                return out != null && out.toLowerCase(Locale.ROOT).contains("dark");
            }
            if (os.contains("win")) {
                String out = run("reg", "query",
                        "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
                        "/v", "AppsUseLightTheme");
                return out != null && out.contains("0x0");
            }
            String scheme = run("gsettings", "get", "org.gnome.desktop.interface", "color-scheme");
            if (scheme != null && scheme.toLowerCase(Locale.ROOT).contains("prefer-dark")) {
                return true;
            }
            String gtk = run("gsettings", "get", "org.gnome.desktop.interface", "gtk-theme");
            return gtk != null && gtk.toLowerCase(Locale.ROOT).contains("dark");
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static String run(String... command) {
        Process process = null;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
            byte[] bytes = process.getInputStream().readAllBytes();
            if (!process.waitFor(500, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                return null;
            }
            return new String(bytes, java.nio.charset.StandardCharsets.UTF_8).trim();
        } catch (Exception ignored) {
            return null;
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private static Color color(int r, int g, int b) {
        return new Color(r, g, b);
    }

    private static Color color(int r, int g, int b, int alpha) {
        return new Color(r, g, b, alpha);
    }

    /** Decode an ARGB integer handed in through a message style. */
    public static Color rgb(int value) {
        return new Color(value);
    }
}
