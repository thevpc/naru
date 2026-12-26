package net.thevpc.naru.desktop;

import net.thevpc.nuts.app.NAppInstall;
import net.thevpc.nuts.app.NAppRun;
import net.thevpc.nuts.app.NAppUninstall;
import net.thevpc.nuts.app.NAppUpdate;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DesktopArgsTest {

    @Test
    void consoleEscapeIsRecognizedAndRemovedOnlyWherePresent() {
        assertFalse(DesktopArgs.isConsole(null));
        assertFalse(DesktopArgs.isConsole(new String[]{"--project", "/tmp/app"}));
        assertTrue(DesktopArgs.isConsole(new String[]{"--console", "-d", "/tmp/app"}));
        assertTrue(DesktopArgs.isConsole(new String[]{"-c"}));
        assertArrayEquals(new String[]{"--project", "/tmp/app", "--session", "s1"},
                DesktopArgs.withoutConsole(new String[]{"-c", "--project", "/tmp/app", "--console", "--session", "s1"}));
    }

    @Test
    void consoleArgsMapTheDesktopProjectFolderFlagToTheConsoleDirectoryFlag() {
        assertArrayEquals(
                new String[]{"--directory", "/tmp/app", "--session", "s1", "--tasks", "/help"},
                DesktopArgs.consoleArgs(new String[]{"-c", "--project", "/tmp/app", "--session", "s1", "--tasks", "/help"}));
        assertArrayEquals(
                new String[]{"-d", "/tmp/app", "--model", "ollama/qwen"},
                DesktopArgs.consoleArgs(new String[]{"-c", "-d", "/tmp/app", "--model", "ollama/qwen"}),
                "an already-console -d spelling stays untouched");
    }

    @Test
    void projectAndSessionFlagsAreReadInBothSpellings() {
        assertEquals("/tmp/app", DesktopArgs.project(new String[]{"--project", "/tmp/app"}));
        assertEquals("/tmp/app", DesktopArgs.project(new String[]{"-d", "/tmp/app"}));
        assertNull(DesktopArgs.project(new String[]{"--project"}));
        assertEquals("uuid-1", DesktopArgs.session(new String[]{"--session", "uuid-1"}));
        assertEquals("uuid-1", DesktopArgs.session(new String[]{"-s", "uuid-1"}));
        assertNull(DesktopArgs.session(new String[]{"-s"}));
    }

    @Test
    void nutsLifecycleHooksArePublicNoArgumentMethods() {
        List<String> annotations = List.of("NAppInstall", "NAppUpdate", "NAppUninstall", "NAppRun");
        for (String name : annotations) {
            Method found = Arrays.stream(NaruDesktop.class.getDeclaredMethods())
                    .filter(m -> has(m, name))
                    .findFirst().orElse(null);
            assertNotNull(found, "missing @" + name + " hook on NaruDesktop");
            assertTrue(Modifier.isPublic(found.getModifiers()), name + " must be public");
            assertEquals(0, found.getParameterCount(), name + " must take no parameters");
        }
    }

    private static boolean has(Method method, String annotationSimpleName) {
        return switch (annotationSimpleName) {
            case "NAppInstall" -> method.isAnnotationPresent(NAppInstall.class);
            case "NAppUpdate" -> method.isAnnotationPresent(NAppUpdate.class);
            case "NAppUninstall" -> method.isAnnotationPresent(NAppUninstall.class);
            case "NAppRun" -> method.isAnnotationPresent(NAppRun.class);
            default -> false;
        };
    }
}
