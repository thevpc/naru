package net.thevpc.naru.desktop;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DesktopLauncherTest {

    @Test
    void installWritesAnExecutableLauncherAndFreedesktopEntry(@TempDir Path home) throws Exception {
        Path desktop = DesktopLauncher.install(home, "naru-desktop --from-test");
        Path command = DesktopLauncher.commandFile(home);
        assertTrue(Files.isRegularFile(desktop));
        assertTrue(Files.isRegularFile(command));
        String script = Files.readString(command);
        assertTrue(script.startsWith("#!/bin/sh\n"), script);
        assertTrue(script.contains("exec naru-desktop --from-test \"$@\""), script);
        String entry = Files.readString(desktop);
        assertTrue(entry.contains("Type=Application"), entry);
        assertTrue(entry.contains("Name=NARU Desktop"), entry);
        assertTrue(entry.contains("Exec=" + command.toAbsolutePath()), entry);
        assertTrue(entry.contains("Terminal=false"), entry);
        if (command.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            assertTrue(Files.isExecutable(command), "the launcher script must be executable");
        }

        assertTrue(DesktopLauncher.uninstall(home));
        assertFalse(Files.exists(desktop));
        assertFalse(Files.exists(command));
        assertFalse(DesktopLauncher.uninstall(home), "uninstalling twice reports nothing left to remove");
    }
}
