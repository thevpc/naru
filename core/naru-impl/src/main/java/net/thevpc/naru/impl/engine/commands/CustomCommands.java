package net.thevpc.naru.impl.engine.commands;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.elem.NPairElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.util.NBlankable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Discovery and template expansion for OpenCode-style custom commands. */
public final class CustomCommands {

    public static final String CONFIG_KEY = "commands";
    public static final String CONFIG_ALT_KEY = "naru.commands";
    private static final Pattern POSITIONAL = Pattern.compile("\\$([1-9][0-9]*)");
    private static final Pattern SHELL_BLOCK = Pattern.compile("!`([^`]*)`");

    private CustomCommands() {
    }

    public static Map<String, CustomCommand> discover(NaruSession session) {
        Map<String, CustomCommand> out = new LinkedHashMap<>();
        Path configHome = configHome();
        if (configHome != null) {
            // lower precedence: global
            scanDir(configHome.resolve("opencode").resolve("commands"), out);
            scanDir(configHome.resolve("opencode").resolve("command"), out);
        }
        if (session != null) {
            Path root = toPath(session.sessionDir());
            NPath wdN = null;
            try {
                wdN = session.workingDir();
            } catch (RuntimeException ignored) {
            }
            Path wd = toPath(wdN);
            List<Path> chain = new ArrayList<>();
            if (root != null) chain.add(root);
            if (wd != null && root != null && !wd.equals(root) && wd.startsWith(root)) {
                Path p = root;
                for (Path part : root.relativize(wd)) {
                    p = p.resolve(part);
                    chain.add(p);
                }
            } else if (root == null && wd != null) {
                chain.add(wd);
            }
            for (Path dir : chain) {
                scanDir(dir.resolve(".opencode").resolve("commands"), out);
                scanDir(dir.resolve(".opencode").resolve("command"), out);
            }
            // explicit configuration map overrides file commands
            readConfigMap(session, CONFIG_KEY, out);
            readConfigMap(session, CONFIG_ALT_KEY, out);
        }
        return out;
    }

    private static void readConfigMap(NaruSession session, String key, Map<String, CustomCommand> out) {
        NElement el = NaruTaskConfig.find(session, key).orNull();
        if (el == null || el.isNull()) return;
        NObjectElement obj = el.asObject().orNull();
        if (obj == null) return;
        for (NPairElement pair : obj.namedPairs()) {
            String name = pair.key().asStringValue().orNull();
            if (NBlankable.isBlank(name)) continue;
            NElement value = pair.value();
            CustomCommand cmd = parseConfigEntry(name.trim(), value, "config:" + key);
            if (cmd != null) out.put(cmd.name(), cmd);
        }
    }

    static CustomCommand parseConfigEntry(String name, NElement value, String source) {
        if (value == null || value.isNull()) return null;
        String direct = value.asStringValue().orNull();
        if (direct != null) {
            return new CustomCommand(name, "", direct, null, null, null, source);
        }
        NObjectElement o = value.asObject().orNull();
        if (o == null) return null;
        String template = o.getStringValue("template").orNull();
        if (NBlankable.isBlank(template)) return null;
        return new CustomCommand(
                name,
                o.getStringValue("description").orNull(),
                template,
                o.getStringValue("agent").orNull(),
                o.getStringValue("model").orNull(),
                bool(o, "subagent", bool(o, "subtask", null)),
                source
        );
    }

    private static Boolean bool(NObjectElement o, String key, Boolean def) {
        NElement e = o.get(key).orNull();
        if (e == null || e.isNull()) return def;
        String s = e.asStringValue().orNull();
        if (s == null) return def;
        s = s.trim().toLowerCase(Locale.ROOT);
        if (s.equals("true")) return true;
        if (s.equals("false")) return false;
        return def;
    }

    private static void scanDir(Path root, Map<String, CustomCommand> out) {
        if (root == null || !Files.isDirectory(root)) return;
        List<Path> files = new ArrayList<>();
        try (java.util.stream.Stream<Path> s = Files.walk(root)) {
            s.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".md"))
                    .sorted(Comparator.comparing(Path::toString))
                    .forEach(files::add);
        } catch (IOException | RuntimeException ignored) {
            return;
        }
        for (Path file : files) {
            String rel = root.relativize(file).toString().replace('\\', '/');
            String name = rel.endsWith(".md") ? rel.substring(0, rel.length() - 3) : rel;
            CustomCommand cmd = parseFile(file, name);
            if (cmd != null) out.put(cmd.name(), cmd);
        }
    }

    static CustomCommand parseFile(Path file, String fallbackName) {
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            if (text == null) return null;
            String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
            Map<String, String> meta = new LinkedHashMap<>();
            String body = normalized;
            if (normalized.startsWith("---\n") || normalized.equals("---")) {
                int end = normalized.indexOf("\n---", 4);
                if (end < 0) end = normalized.indexOf("\n...", 4);
                if (end > 0) {
                    String header = normalized.substring(4, end);
                    body = normalized.substring(Math.min(normalized.length(), end + 4));
                    parseFrontMatter(header, meta);
                }
            }
            String tmpl = meta.get("template");
            if (NBlankable.isBlank(tmpl)) {
                tmpl = body.trim();
            }
            if (NBlankable.isBlank(tmpl)) return null;
            Boolean subagent = parseBoolean(meta.get("subagent"));
            if (subagent == null) subagent = parseBoolean(meta.get("subtask"));
            String name = meta.getOrDefault("name", fallbackName);
            if (NBlankable.isBlank(name)) name = fallbackName;
            return new CustomCommand(
                    name.trim(),
                    meta.get("description"),
                    tmpl,
                    blankToNull(meta.get("agent")),
                    blankToNull(meta.get("model")),
                    subagent,
                    file.toAbsolutePath().normalize().toString()
            );
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static void parseFrontMatter(String header, Map<String, String> meta) {
        for (String raw : header.split("\n", -1)) {
            String s = raw.trim();
            if (s.isEmpty() || s.startsWith("#")) continue;
            int c = s.indexOf(':');
            if (c <= 0) continue;
            String key = s.substring(0, c).trim().toLowerCase(Locale.ROOT);
            String val = unquote(s.substring(c + 1).trim());
            meta.put(key, val);
        }
    }

    private static Boolean parseBoolean(String s) {
        if (s == null) return null;
        String v = s.trim().toLowerCase(Locale.ROOT);
        if (v.equals("true")) return true;
        if (v.equals("false")) return false;
        return null;
    }

    private static String blankToNull(String s) {
        return NBlankable.isBlank(s) ? null : s.trim();
    }

    private static String unquote(String v) {
        if (v == null) return null;
        String s = v.trim();
        if (s.length() >= 2) {
            char a = s.charAt(0), b = s.charAt(s.length() - 1);
            if ((a == '"' && b == '"') || (a == '\'' && b == '\'')) {
                return s.substring(1, s.length() - 1);
            }
        }
        return s;
    }

    /** Expand {@code $ARGUMENTS}, positional {@code $1..$n}, and fallback arguments. */
    public static String expandTemplate(String template, String rawArgument) {
        String tmpl = template == null ? "" : template;
        String raw = rawArgument == null ? "" : rawArgument.trim();
        boolean hasArguments = tmpl.contains("$ARGUMENTS");
        int maxPositional = 0;
        Matcher pm = POSITIONAL.matcher(tmpl);
        while (pm.find()) {
            try {
                maxPositional = Math.max(maxPositional, Integer.parseInt(pm.group(1)));
            } catch (NumberFormatException ignored) {
            }
        }
        String out = tmpl.replace("$ARGUMENTS", raw);
        if (maxPositional > 0) {
            List<String> tokens = splitArgs(raw);
            for (int i = 1; i <= maxPositional; i++) {
                String value;
                if (i == maxPositional) {
                    value = tokens.size() >= i
                            ? String.join(" ", tokens.subList(i - 1, tokens.size()))
                            : "";
                } else {
                    value = tokens.size() >= i ? tokens.get(i - 1) : "";
                }
                out = out.replaceAll("\\$" + i + "(?![0-9])",
                        Matcher.quoteReplacement(value));
            }
        }
        if (!hasArguments && maxPositional == 0 && !raw.isEmpty()) {
            if (!out.isEmpty() && !out.endsWith("\n")) out += "\n";
            out += "\n" + raw;
        }
        return out;
    }

    static List<String> splitArgs(String s) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        StringBuilder cur = new StringBuilder();
        boolean inSingle = false, inDouble = false, any = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
                any = true;
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble;
                any = true;
            } else if (Character.isWhitespace(c) && !inSingle && !inDouble) {
                if (cur.length() > 0 || any) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    any = false;
                }
            } else {
                cur.append(c);
                any = true;
            }
        }
        if (cur.length() > 0 || any) out.add(cur.toString());
        return out;
    }

    /** Expand and execute {@code !`shell`} blocks in the template, in document order. */
    public static ShellExpansion expandShellBlocks(String template, NaruTask task, String rawArgument) {
        String expanded = expandTemplate(template, rawArgument);
        Matcher m = SHELL_BLOCK.matcher(expanded);
        StringBuilder out = new StringBuilder();
        int last = 0;
        while (m.find()) {
            out.append(expanded, last, m.start());
            String cmd = m.group(1);
            if (task != null) {
                net.thevpc.naru.api.access.NaruResource shell =
                        net.thevpc.naru.api.access.NaruResource.shell(cmd);
                net.thevpc.naru.api.access.NaruAccessDecision decision =
                        net.thevpc.naru.api.access.NaruAccessGuard.check(
                                task, shell, net.thevpc.naru.api.access.NaruAction.EXECUTE);
                if (!decision.allowed()) {
                    return new ShellExpansion("", net.thevpc.naru.api.access.NaruAccessGuard.denyMessage(
                            task, shell, net.thevpc.naru.api.access.NaruAction.EXECUTE, decision));
                }
                ShellRun run = runShell(task, cmd, 30);
                if (run.timedOut) {
                    return new ShellExpansion("", "Error: command shell block timed out: " + cmd);
                }
                if (run.exitCode != 0) {
                    return new ShellExpansion("", "Error: command shell block failed (exit "
                            + run.exitCode + "): " + run.output.strip());
                }
                out.append(run.output.stripTrailing());
            }
            last = m.end();
        }
        out.append(expanded, last, expanded.length());
        return new ShellExpansion(out.toString(), null);
    }

    private record ShellRun(int exitCode, String output, boolean timedOut) {
    }

    private static ShellRun runShell(NaruTask task, String command, int timeoutSeconds) {
        try {
            ProcessBuilder pb = new ProcessBuilder("/bin/sh", "-c", command);
            try {
                Path dir = task.workingDir().toFile().get().toPath();
                if (Files.isDirectory(dir)) pb.directory(dir.toFile());
            } catch (RuntimeException ignored) {
            }
            pb.redirectErrorStream(true);
            Process p = pb.start();
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            Thread reader = Thread.ofVirtual().start(() -> {
                try (java.io.InputStream in = p.getInputStream()) {
                    byte[] chunk = new byte[4096];
                    int n;
                    while ((n = in.read(chunk)) >= 0) {
                        synchronized (buf) {
                            if (buf.size() < 64 * 1024) {
                                buf.write(chunk, 0, Math.min(n, 64 * 1024 - buf.size()));
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            });
            boolean finished = p.waitFor(timeoutSeconds, java.util.concurrent.TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS);
            }
            reader.join(2_000);
            String out;
            synchronized (buf) {
                out = buf.toString(StandardCharsets.UTF_8);
            }
            return new ShellRun(finished ? p.exitValue() : -1, out, !finished);
        } catch (Exception e) {
            return new ShellRun(-1, "could not run command: " + e.getMessage(), false);
        }
    }

    public record ShellExpansion(String text, String error) {
        public boolean failed() { return error != null; }
    }

    private static Path configHome() {
        String xdg = System.getenv("XDG_CONFIG_HOME");
        if (!NBlankable.isBlank(xdg)) return Path.of(xdg);
        String home = System.getProperty("user.home");
        return home == null ? null : Path.of(home).resolve(".config");
    }

    private static Path toPath(NPath p) {
        if (p == null) return null;
        try {
            return p.toFile().get().toPath().toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
