package net.thevpc.naru.desktop;

import javax.swing.KeyStroke;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.prefs.Preferences;

/**
 * Configurable navigation keybindings. Values are stored in desktop preferences and edited
 * from Settings; every action accepts a Swing key-stroke string such as {@code control L} or
 * {@code F6}. Invalid values are ignored and the default stays in effect.
 */
public final class DesktopKeybinds {

    public record Binding(String action, String label, String defaultStroke) {
    }

    public static final String NEW_SESSION = "newSession";
    public static final String FOCUS_COMPOSER = "focusComposer";
    public static final String FOCUS_SESSION_FILTER = "focusSessionFilter";
    public static final String CYCLE_WORKSPACE_FOCUS = "cycleWorkspaceFocus";
    public static final String RENAME_SESSION = "renameSession";
    public static final String SETTINGS = "settings";

    private static final Map<String, Binding> BINDINGS = new LinkedHashMap<>();

    static {
        BINDINGS.put(NEW_SESSION, new Binding(NEW_SESSION, "New session", "control N"));
        BINDINGS.put(FOCUS_COMPOSER, new Binding(FOCUS_COMPOSER, "Focus composer", "control L"));
        BINDINGS.put(FOCUS_SESSION_FILTER, new Binding(FOCUS_SESSION_FILTER, "Focus session filter", "control shift F"));
        BINDINGS.put(CYCLE_WORKSPACE_FOCUS, new Binding(CYCLE_WORKSPACE_FOCUS, "Cycle workspace focus", "F6"));
        BINDINGS.put(RENAME_SESSION, new Binding(RENAME_SESSION, "Rename session", "F2"));
        BINDINGS.put(SETTINGS, new Binding(SETTINGS, "Open settings", "control COMMA"));
    }

    private DesktopKeybinds() {
    }

    public static Map<String, Binding> bindings() {
        return BINDINGS;
    }

    public static String configured(String action) {
        Binding b = BINDINGS.get(action);
        if (b == null) return null;
        return preferences().get("keybind." + action, b.defaultStroke());
    }

    public static String displayStroke(String action) {
        String raw = configured(action);
        KeyStroke ks = parse(raw);
        Binding b = BINDINGS.get(action);
        if (ks == null) {
            ks = parse(b == null ? null : b.defaultStroke());
            raw = b == null ? "" : b.defaultStroke();
        }
        return raw;
    }

    public static KeyStroke stroke(String action) {
        Binding b = BINDINGS.get(action);
        String raw = configured(action);
        KeyStroke ks = parse(raw);
        if (ks != null) return ks;
        return b == null ? null : parse(b.defaultStroke());
    }

    /** Store a binding. Returns false (and keeps the old value) when the string is invalid. */
    public static boolean set(String action, String stroke) {
        if (!BINDINGS.containsKey(action)) return false;
        KeyStroke parsed = parse(stroke);
        if (parsed == null) return false;
        Binding b = BINDINGS.get(action);
        String normalized = stroke == null ? "" : stroke.trim();
        if (normalized.equalsIgnoreCase(b.defaultStroke())) {
            preferences().remove("keybind." + action);
        } else {
            preferences().put("keybind." + action, normalized);
        }
        return true;
    }

    public static void reset(String action) {
        if (BINDINGS.containsKey(action)) {
            preferences().remove("keybind." + action);
        }
    }

    public static void resetAll() {
        for (String action : BINDINGS.keySet()) reset(action);
    }

    public static KeystrokeParse parseResult(String stroke) {
        KeyStroke ks = parse(stroke);
        return new KeystrokeParse(ks, ks == null ? "invalid key stroke: " + stroke : null);
    }

    public record KeystrokeParse(KeyStroke stroke, String error) {
        public boolean ok() { return stroke != null; }
    }

    public static KeyStroke parse(String stroke) {
        if (stroke == null || stroke.trim().isEmpty()) return null;
        String raw = stroke.trim();
        String[] parts = raw.split("[+\\s]+");
        StringBuilder norm = new StringBuilder();
        boolean haveKey = false;
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i];
            if (p.isEmpty()) continue;
            String lower = p.toLowerCase(java.util.Locale.ROOT);
            String mapped;
            switch (lower) {
                case "ctrl", "control" -> mapped = "control";
                case "shift" -> mapped = "shift";
                case "alt", "option" -> mapped = "alt";
                case "meta", "cmd", "command", "super" -> mapped = "meta";
                default -> {
                    if (i < parts.length - 1) return null; // modifier expected before final key
                    mapped = p.length() == 1 ? p.toUpperCase(java.util.Locale.ROOT) : p;
                    haveKey = true;
                }
            }
            if (norm.length() > 0) norm.append(' ');
            norm.append(mapped);
        }
        if (!haveKey) return null;
        KeyStroke ks = KeyStroke.getKeyStroke(norm.toString());
        if (ks == null) {
            ks = KeyStroke.getKeyStroke(raw);
        }
        return ks;
    }

    private static Preferences preferences() {
        return Preferences.userNodeForPackage(DesktopKeybinds.class);
    }
}
