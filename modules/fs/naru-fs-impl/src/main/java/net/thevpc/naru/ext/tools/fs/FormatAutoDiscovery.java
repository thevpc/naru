package net.thevpc.naru.ext.tools.fs;

import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.util.NBlankable;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Optional auto-detection of installed formatters when no explicit
 * {@code naru.fs.format.commands} mapping matches a file. Disable with
 * {@code naru.fs.format.auto=false}; add search directories with
 * {@code naru.fs.format.auto.path}.
 */
final class FormatAutoDiscovery {

    static final String AUTO_ENABLED = "naru.fs.format.auto";
    static final String AUTO_PATH = "naru.fs.format.auto.path";

    private FormatAutoDiscovery() {
    }

    static String commandFor(NaruTask task, Path file) {
        if (file == null) return null;
        if (!NaruTaskConfig.getBoolean(task, AUTO_ENABLED, true)) return null;
        String name = file.getFileName() == null ? "" : file.getFileName().toString().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1) : name;
        for (String candidate : candidates(ext)) {
            String exeName = candidate.split("\\s+", 2)[0];
            Path exe = findExecutable(task, exeName);
            if (exe != null) {
                String rest = candidate.substring(exeName.length());
                return quoteIfNeeded(exe.toString()) + rest;
            }
        }
        return null;
    }

    private static String[] candidates(String ext) {
        return switch (ext) {
            case "java" -> new String[]{"google-java-format --replace {file}"};
            case "kt", "kts" -> new String[]{"ktlint -F {file}"};
            case "py" -> new String[]{"black --quiet {file}", "ruff format --quiet {file}"};
            case "go" -> new String[]{"gofmt -w {file}"};
            case "rs" -> new String[]{"rustfmt {file}"};
            case "c", "h", "cc", "cpp", "cxx", "hpp" -> new String[]{"clang-format -i {file}"};
            case "js", "mjs", "cjs", "jsx", "ts", "tsx", "json", "css", "scss", "html", "htm",
                 "md", "yaml", "yml" -> new String[]{"prettier --write {file}"};
            case "sh", "bash" -> new String[]{"shfmt -w {file}"};
            default -> new String[0];
        };
    }

    private static Path findExecutable(NaruTask task, String exe) {
        List<Path> dirs = new ArrayList<>();
        String configured = NaruTaskConfig.getString(task, AUTO_PATH, null);
        if (!NBlankable.isBlank(configured)) {
            for (String d : configured.split(Pattern.quote(File.pathSeparator))) {
                if (!d.isBlank()) dirs.add(Path.of(d.trim()));
            }
        }
        String pathEnv = System.getenv("PATH");
        if (!NBlankable.isBlank(pathEnv)) {
            for (String d : pathEnv.split(Pattern.quote(File.pathSeparator))) {
                if (!d.isBlank()) dirs.add(Path.of(d.trim()));
            }
        }
        for (Path dir : dirs) {
            try {
                Path candidate = dir.resolve(exe);
                if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) return candidate.toAbsolutePath();
            } catch (RuntimeException ignored) {
            }
        }
        return null;
    }

    private static String quoteIfNeeded(String value) {
        if (value.indexOf(' ') >= 0 || value.indexOf('\t') >= 0) {
            return "\"" + value.replace("\"", "\\\"") + "\"";
        }
        return value;
    }
}
