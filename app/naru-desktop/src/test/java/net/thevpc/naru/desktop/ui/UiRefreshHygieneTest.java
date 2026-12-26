package net.thevpc.naru.desktop.ui;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The refresh's hygiene rules, checked where code cannot erode them: colour lives in UiTheme (plus
 * the stored group presets and BlockStyle's syntax vocabulary), and colour emoji do not return to
 * the window chrome or composer.
 */
class UiRefreshHygieneTest {

    private static final Pattern RAW_COLOR = Pattern.compile(
            "new Color\\s*\\(|Color\\.(BLACK|WHITE|GRAY|LIGHT_GRAY|DARK_GRAY)\\b");
    private static final Set<String> COLOR_OWNERS = Set.of(
            "UiTheme.java", "UiPalette.java", "BlockStyle.java", "GroupPresets.java");
    private static final Set<String> NO_EMOJI = Set.of(
            "\uD83D\uDDD1", // trash
            "\u2728",       // sparkles
            "\u26A1",       // lightning
            "\uD83D\uDCCE", // paperclip
            "\u23F3",       // hourglass
            "\uD83E\uDDE0", // brain
            "\u27A4");      // arrow head

    @Test
    void hardCodedColoursStayInsideTheThemeVocabulary() throws IOException {
        Path root = desktopSources();
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String name = file.getFileName().toString();
                if (COLOR_OWNERS.contains(name)
                        || file.toString().contains("/smoke/")
                        || file.toString().contains("/spike/")) {
                    continue;
                }
                String text = Files.readString(file);
                if (RAW_COLOR.matcher(text).find()) {
                    offenders.add(root.relativize(file).toString());
                }
            }
        }
        assertTrue(offenders.isEmpty(), "raw colours outside UiTheme: " + offenders);
    }

    @Test
    void noColourEmojiRemainInProductionSources() throws IOException {
        Path root = desktopSources();
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                if (file.toString().contains("/smoke/") || file.toString().contains("/spike/")) {
                    continue;
                }
                String text = Files.readString(file);
                for (String emoji : NO_EMOJI) {
                    if (text.contains(emoji)) {
                        offenders.add(root.relativize(file) + " contains " + emoji);
                    }
                }
            }
        }
        assertTrue(offenders.isEmpty(), "emoji returned to production UI: " + offenders);
    }

    private static Path desktopSources() {
        String home = System.getProperty("user.dir", ".");
        Path candidate = Path.of(home, "src/main/java/net/thevpc/naru/desktop");
        if (Files.isDirectory(candidate)) {
            return candidate;
        }
        candidate = Path.of("app/naru-desktop/src/main/java/net/thevpc/naru/desktop");
        assertTrue(Files.isDirectory(candidate), "desktop sources not found from " + home);
        return candidate;
    }
}
