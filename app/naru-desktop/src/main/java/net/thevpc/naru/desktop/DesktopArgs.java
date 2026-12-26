package net.thevpc.naru.desktop;

import java.util.ArrayList;
import java.util.List;

/**
 * Command-line parsing for the desktop entry point. Kept separate from Swing startup so the
 * {@code -c/--console} escape and the session/project selection flags can be tested headlessly.
 */
public final class DesktopArgs {

    private DesktopArgs() {
    }

    /** True for {@code -c} or {@code --console}: hand this invocation to the terminal console. */
    public static boolean isConsole(String[] args) {
        if (args == null) {
            return false;
        }
        for (String arg : args) {
            if ("-c".equals(arg) || "--console".equals(arg)) {
                return true;
            }
        }
        return false;
    }

    /** Remove only the console switch, preserving every other argument for the console parser. */
    public static String[] withoutConsole(String[] args) {
        if (args == null) {
            return new String[0];
        }
        List<String> out = new ArrayList<>(args.length);
        for (String arg : args) {
            if (!"-c".equals(arg) && !"--console".equals(arg)) {
                out.add(arg);
            }
        }
        return out.toArray(new String[0]);
    }

    /**
     * Console-processor arguments from desktop arguments. The desktop treats {@code --project}
     * and {@code -d} as the project directory; the console processor spells that
     * {@code --directory} (its own {@code --project} means a project reference). Map the desktop
     * spelling so the escape lands in the same folder.
     */
    public static String[] consoleArgs(String[] args) {
        String[] base = withoutConsole(args);
        List<String> out = new ArrayList<>(base.length);
        for (int i = 0; i < base.length; i++) {
            String arg = base[i];
            if ("--project".equals(arg) && i + 1 < base.length) {
                out.add("--directory");
                out.add(base[i + 1]);
                i++;
            } else {
                out.add(arg);
            }
        }
        return out.toArray(new String[0]);
    }

    /** The project directory from {@code --project <dir>} / {@code -d <dir>}, or null. */
    public static String project(String[] args) {
        if (args == null) {
            return null;
        }
        for (int i = 0; i < args.length; i++) {
            if (("--project".equals(args[i]) || "-d".equals(args[i])) && i + 1 < args.length) {
                return args[i + 1];
            }
        }
        return null;
    }

    /** The session to reopen from {@code --session <uuid>} / {@code -s <uuid>}, or null. */
    public static String session(String[] args) {
        if (args == null) {
            return null;
        }
        for (int i = 0; i < args.length; i++) {
            if (("--session".equals(args[i]) || "-s".equals(args[i])) && i + 1 < args.length) {
                return args[i + 1];
            }
        }
        return null;
    }
}
