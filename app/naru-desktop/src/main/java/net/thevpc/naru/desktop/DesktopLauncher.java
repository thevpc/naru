package net.thevpc.naru.desktop;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;

/**
 * Desktop launcher integration for the Nuts {@code @NAppInstall}/{@code @NAppUninstall} hooks.
 *
 * <p>On Linux this writes a small executable launcher in {@code ~/.local/bin/naru-desktop} and a
 * freedesktop {@code .desktop} entry under {@code ~/.local/share/applications}. The paths and
 * command are parameters so the behaviour can be tested in a temp home without touching the
 * developer's real desktop.
 */
public final class DesktopLauncher {

    public static final String DESKTOP_FILE = "naru-desktop.desktop";
    public static final String COMMAND_FILE = "naru-desktop";

    private DesktopLauncher() {
    }

    public static Path desktopFile(Path home) {
        return home.resolve(".local").resolve("share").resolve("applications").resolve(DESKTOP_FILE);
    }

    public static Path commandFile(Path home) {
        return home.resolve(".local").resolve("bin").resolve(COMMAND_FILE);
    }

    /** Install the shell launcher and its desktop entry. Returns the path of the .desktop entry. */
    public static Path install(Path home, String command) throws IOException {
        String launch = command == null || command.isBlank() ? COMMAND_FILE : command.trim();
        Path commandFile = commandFile(home);
        if (commandFile.getParent() != null) {
            Files.createDirectories(commandFile.getParent());
        }
        String script = "#!/bin/sh\nexec " + launch + " \"$@\"\n";
        Files.writeString(commandFile, script, StandardCharsets.UTF_8);
        try {
            Files.setPosixFilePermissions(commandFile, EnumSet.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE,
                    PosixFilePermission.GROUP_READ,
                    PosixFilePermission.GROUP_EXECUTE,
                    PosixFilePermission.OTHERS_READ,
                    PosixFilePermission.OTHERS_EXECUTE));
        } catch (UnsupportedOperationException | IOException ignored) {
            // non-POSIX filesystems fall back to the default file permissions
        }
        Path desktop = desktopFile(home);
        if (desktop.getParent() != null) {
            Files.createDirectories(desktop.getParent());
        }
        String entry = "[Desktop Entry]\n"
                + "Type=Application\n"
                + "Name=NARU Desktop\n"
                + "Comment=NARU AI Reasoning Unit desktop cockpit\n"
                + "Exec=" + commandFile.toAbsolutePath() + " %U\n"
                + "Terminal=false\n"
                + "Categories=Development;IDE;\n"
                + "StartupWMClass=NARU\n";
        Files.writeString(desktop, entry, StandardCharsets.UTF_8);
        return desktop;
    }

    /** Remove the launcher files, returning true when at least one existed. */
    public static boolean uninstall(Path home) {
        boolean removed = false;
        try {
            removed |= Files.deleteIfExists(commandFile(home));
        } catch (IOException ignored) {
            // leave it; the caller still tries the desktop entry
        }
        try {
            removed |= Files.deleteIfExists(desktopFile(home));
        } catch (IOException ignored) {
            // nothing else to clean
        }
        return removed;
    }

    /** The command a launcher should exec; overridable for packaged test builds. */
    public static String currentCommand() {
        String override = System.getProperty("naru.desktop.launcher", "");
        return override.isBlank() ? COMMAND_FILE : override;
    }

    public static Path installCurrent() throws IOException {
        return install(Path.of(System.getProperty("user.home", ".")), currentCommand());
    }

    public static boolean uninstallCurrent() {
        return uninstall(Path.of(System.getProperty("user.home", ".")));
    }
}
