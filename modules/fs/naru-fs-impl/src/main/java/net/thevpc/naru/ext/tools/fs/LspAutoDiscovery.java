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

/**
 * Optional auto-detection of installed language servers when no explicit
 * {@code naru.fs.lsp.commands}/{@code naru.fs.lsp.servers} mapping matches a file.
 * Disable with {@code naru.fs.lsp.auto=false}; add search directories with
 * {@code naru.fs.lsp.auto.path} (path-separator separated, appended before PATH).
 */
final class LspAutoDiscovery {

    static final String AUTO_ENABLED = "naru.fs.lsp.auto";
    static final String AUTO_PATH = "naru.fs.lsp.auto.path";

    private LspAutoDiscovery() {
    }

    static String commandFor(NaruTask task, Path file) {
        if (file == null) return null;
        if (!NaruTaskConfig.getBoolean(task, AUTO_ENABLED, true)) return null;
        String name = file.getFileName() == null ? "" : file.getFileName().toString().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1) : name;
        for (String candidate : candidates(ext)) {
            Path exe = findExecutable(task, candidate);
            if (exe != null) {
                String[] parts = candidate.split("\\s+");
                String cmd = quoteIfNeeded(exe.toString());
                for (int i = 1; i < parts.length; i++) cmd += " " + parts[i];
                return cmd;
            }
        }
        return null;
    }

    private static String[] candidates(String ext) {
        return switch (ext) {
            case "java" -> new String[]{"jdtls"};
            case "kt", "kts" -> new String[]{"kotlin-language-server"};
            case "py" -> new String[]{"pyright-langserver --stdio", "pylsp"};
            case "go" -> new String[]{"gopls serve", "gopls"};
            case "rs" -> new String[]{"rust-analyzer"};
            case "c", "h", "cc", "cpp", "cxx", "hpp" -> new String[]{"clangd"};
            case "cs" -> new String[]{"omnisharp -lsp"};
            case "js", "mjs", "cjs", "jsx", "ts", "tsx" -> new String[]{"typescript-language-server --stdio"};
            case "json" -> new String[]{"vscode-json-language-server --stdio"};
            case "yaml", "yml" -> new String[]{"yaml-language-server --stdio"};
            case "sh", "bash" -> new String[]{"bash-language-server start"};
            case "md" -> new String[]{"marksman server"};
            default -> new String[0];
        };
    }

    private static Path findExecutable(NaruTask task, String command) {
        String[] parts = command.trim().split("\\s+");
        if (parts.length == 0 || parts[0].isEmpty()) return null;
        String exe = parts[0];
        List<Path> dirs = new ArrayList<>();
        String configured = NaruTaskConfig.getString(task, AUTO_PATH, null);
        if (!NBlankable.isBlank(configured)) {
            for (String d : configured.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
                if (!d.isBlank()) dirs.add(Path.of(d.trim()));
            }
        }
        String pathEnv = System.getenv("PATH");
        if (!NBlankable.isBlank(pathEnv)) {
            for (String d : pathEnv.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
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
