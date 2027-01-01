package net.thevpc.naru.ext.tools.fs;

import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.elem.NPairElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.util.NBlankable;
import net.thevpc.nuts.util.NOptional;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Runs per-project formatter and diagnostics commands after a file tool writes.
 *
 * <p>Configuration is resolved through {@link NaruTaskConfig} so a project can set it in
 * its config file, session environment, task environment or agent file:
 * <ul>
 *   <li>{@code naru.fs.format.commands}: command string or map of extension/glob to command</li>
 *   <li>{@code naru.fs.diagnostics.commands}: command string or map, run after formatting</li>
 *   <li>{@code naru.fs.format.enabled}, {@code naru.fs.diagnostics.enabled}: default {@code true}</li>
 *   <li>{@code naru.fs.format.timeoutSeconds}, {@code naru.fs.diagnostics.timeoutSeconds}: default 30</li>
 * </ul>
 *
 * <p>A command template may contain {@code {file}}; otherwise the file path is appended.
 * Both commands run in the task's working directory. Output is bounded before it is added
 * to the tool result, because tool results become model context and an unbounded compiler
 * log would overflow the next request.
 */
public final class FilePostEditTasks {

    public static final String FORMAT_COMMANDS = "naru.fs.format.commands";
    public static final String DIAGNOSTICS_COMMANDS = "naru.fs.diagnostics.commands";
    public static final String FORMAT_ENABLED = "naru.fs.format.enabled";
    public static final String DIAGNOSTICS_ENABLED = "naru.fs.diagnostics.enabled";
    public static final String FORMAT_TIMEOUT = "naru.fs.format.timeoutSeconds";
    public static final String DIAGNOSTICS_TIMEOUT = "naru.fs.diagnostics.timeoutSeconds";
    public static final String LSP_COMMANDS_KEY = LspDiagnostics.COMMANDS;

    private static final int MAX_OUTPUT_CHARS = 6_000;
    private static final int MAX_CAPTURED_BYTES = 64 * 1024;

    private FilePostEditTasks() {
    }

    /** Suffix to append to a successful write/edit tool result, or an empty string. */
    public static String afterWrite(NaruTask task, NPath path) {
        if (task == null || path == null) {
            return "";
        }
        StringBuilder extra = new StringBuilder();
        if (NaruTaskConfig.getBoolean(task, FORMAT_ENABLED, true)) {
            String command = commandFor(task, FORMAT_COMMANDS, path);
            if (NBlankable.isBlank(command)) {
                try {
                    command = FormatAutoDiscovery.commandFor(task, path.toFile().get().toPath());
                } catch (RuntimeException ignored) {
                }
            }
            if (!NBlankable.isBlank(command)) {
                byte[] before = readQuietly(path);
                RunResult run = run(task, command, path, timeoutSeconds(task, FORMAT_TIMEOUT));
                byte[] after = readQuietly(path);
                boolean changed = !Arrays.equals(before, after);
                if (run.timedOut) {
                    extra.append("\nWarning: formatter timed out after ")
                            .append(timeoutSeconds(task, FORMAT_TIMEOUT)).append("s.");
                } else if (run.exitCode != 0) {
                    extra.append("\nWarning: formatter exited with ").append(run.exitCode);
                    String output = clip(run.output);
                    if (!output.isBlank()) {
                        extra.append(":\n").append(output);
                    }
                } else if (changed) {
                    extra.append("\nAuto-formatted ").append(path.name())
                            .append(" using `").append(command.trim()).append("`.");
                }
            }
        }
        if (NaruTaskConfig.getBoolean(task, DIAGNOSTICS_ENABLED, true)) {
            String command = commandFor(task, DIAGNOSTICS_COMMANDS, path);
            if (!NBlankable.isBlank(command)) {
                RunResult run = run(task, command, path, timeoutSeconds(task, DIAGNOSTICS_TIMEOUT));
                String output = clip(run.output);
                if (run.timedOut) {
                    extra.append("\nDiagnostics timed out after ")
                            .append(timeoutSeconds(task, DIAGNOSTICS_TIMEOUT)).append("s.");
                } else if (!output.isBlank()) {
                    extra.append("\nDiagnostics for ").append(path.name())
                            .append(" (exit ").append(run.exitCode).append("):\n").append(output);
                } else if (run.exitCode != 0) {
                    extra.append("\nDiagnostics command for ").append(path.name())
                            .append(" exited with ").append(run.exitCode).append('.');
                }
            }
        }
        if (NaruTaskConfig.getBoolean(task, LspDiagnostics.ENABLED, true)) {
            String lsp = LspDiagnostics.diagnose(task, path);
            if (!NBlankable.isBlank(lsp)) {
                extra.append(lsp);
            }
        }
        return extra.toString();
    }

    private static int timeoutSeconds(NaruTask task, String key) {
        return NaruTaskConfig.getPositiveInt(task, key, 30);
    }

    static String commandFor(NaruTask task, String configKey, NPath path) {
        return valueCommand(configuredValue(task, configKey, path));
    }

    /** The matching map entry (or the direct value) for a per-extension config key. */
    static NElement configuredValue(NaruTask task, String configKey, NPath path) {
        NOptional<NElement> found = NaruTaskConfig.find(task, configKey);
        if (!found.isPresent()) {
            return null;
        }
        NElement config = found.get();
        if (config == null || config.isNull()) {
            return null;
        }
        if (config.isAnyString()) return config;
        NObjectElement map = config.asObject().orNull();
        if (map == null) {
            return null;
        }
        String fileName = path.name().toLowerCase(Locale.ROOT);
        int dot = fileName.lastIndexOf('.');
        String ext = dot >= 0 ? fileName.substring(dot + 1) : "";
        List<String> keys = new ArrayList<>();
        keys.add(fileName);
        if (!ext.isEmpty()) {
            keys.add(ext);
            keys.add("." + ext);
            keys.add("*." + ext);
        }
        keys.add("*");
        for (String key : keys) {
            for (NPairElement pair : map.namedPairs()) {
                String k = pair.key().asStringValue().orNull();
                if (k == null) continue;
                String kl = k.trim().toLowerCase(Locale.ROOT);
                if (kl.equals(key)) {
                    return pair.value();
                }
            }
        }
        return null;
    }

    private static String valueCommand(NElement value) {
        if (value == null || value.isNull()) return null;
        String s = value.asStringValue().orNull();
        if (s != null) return NBlankable.isBlank(s) ? null : s;
        NObjectElement o = value.asObject().orNull();
        if (o != null) {
            String cmd = o.getStringValue("command").orNull();
            List<String> args = new ArrayList<>();
            NElement rawArgs = o.get("args").orNull();
            if (rawArgs != null && rawArgs.isAnyArray()) {
                for (NElement a : rawArgs.asArray().get()) {
                    a.asStringValue().ifPresent(args::add);
                }
            }
            if (!NBlankable.isBlank(cmd)) {
                if (args.isEmpty()) return cmd;
                StringBuilder sb = new StringBuilder(cmd);
                for (String a : args) sb.append(' ').append(a);
                return sb.toString();
            }
            if (!args.isEmpty()) {
                return String.join(" ", args);
            }
        }
        return null;
    }

    private record RunResult(int exitCode, String output, boolean timedOut) {
    }

    private static RunResult run(NaruTask task, String template, NPath file, int timeoutSeconds) {
        String path = file.toString();
        String command = template.contains("{file}")
                ? template.replace("{file}", shellQuote(path))
                : template + " " + shellQuote(path);
        List<String> argv = isWindows()
                ? List.of("cmd.exe", "/c", command)
                : List.of("/bin/sh", "-c", command);
        ProcessBuilder pb = new ProcessBuilder(argv);
        pb.directory(task.workingDir().toFile().get());
        pb.redirectErrorStream(true);
        Process process;
        try {
            process = pb.start();
        } catch (Exception e) {
            return new RunResult(-1, "could not start command: " + e.getMessage(), false);
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        Thread reader = Thread.ofVirtual().start(() -> drain(process.getInputStream(), buffer));
        boolean finished;
        try {
            finished = process.waitFor(Math.max(1, timeoutSeconds), TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                process.waitFor(2, TimeUnit.SECONDS);
            }
            reader.join(2_000);
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            return new RunResult(-1, "interrupted: " + e.getMessage(), false);
        }
        String output;
        synchronized (buffer) {
            output = buffer.toString(StandardCharsets.UTF_8);
        }
        return new RunResult(finished ? process.exitValue() : -1, output, !finished);
    }

    private static void drain(InputStream in, ByteArrayOutputStream buffer) {
        try (in) {
            byte[] chunk = new byte[4096];
            int n;
            while ((n = in.read(chunk)) >= 0) {
                synchronized (buffer) {
                    if (buffer.size() < MAX_CAPTURED_BYTES) {
                        int take = Math.min(n, MAX_CAPTURED_BYTES - buffer.size());
                        buffer.write(chunk, 0, take);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static String clip(String output) {
        if (output == null) return "";
        String trimmed = output.strip();
        if (trimmed.length() <= MAX_OUTPUT_CHARS) return trimmed;
        return trimmed.substring(0, MAX_OUTPUT_CHARS)
                + "\n... [diagnostics output truncated]";
    }

    private static byte[] readQuietly(NPath path) {
        try {
            return Files.readAllBytes(path.toFile().get().toPath());
        } catch (Exception e) {
            return new byte[0];
        }
    }

    private static String shellQuote(String value) {
        if (isWindows()) {
            return "\"" + value.replace("\"", "\\\"") + "\"";
        }
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
