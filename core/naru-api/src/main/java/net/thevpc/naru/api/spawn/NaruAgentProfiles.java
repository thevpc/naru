package net.thevpc.naru.api.spawn;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.util.NBlankable;
import net.thevpc.nuts.util.NOptional;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Discovers OpenCode-style agent markdown files.
 *
 * <p>Global agents live under {@code ~/.config/opencode/agents}; project agents live under
 * {@code .opencode/agents} (recursively) with nested paths becoming part of the agent id.
 * Project definitions override global ones with the same id.
 */
public final class NaruAgentProfiles {

    private NaruAgentProfiles() {
    }

    public static Map<String, NaruAgentProfile> discover(NaruSession session) {
        Map<String, NaruAgentProfile> out = new LinkedHashMap<>();
        NPath configHome = configHome();
        if (configHome != null) {
            scanRoot(configHome.resolve("opencode").resolve("agents"), out);
        }
        NPath sessionDir = session == null ? null : session.sessionDir();
        if (sessionDir != null) {
            scanRoot(sessionDir.resolve(".opencode").resolve("agents"), out);
            NPath wd = sessionDir;
            try {
                // a session working directory may sit under the project root; walk up to find
                // the nearest project .opencode/agents if sessionDir itself has none
                if (!wd.resolve(".opencode").resolve("agents").exists()) {
                    NPath p = sessionDir.parent();
                    while (p != null) {
                        NPath candidate = p.resolve(".opencode").resolve("agents");
                        if (candidate.exists()) {
                            scanRoot(candidate, out);
                            break;
                        }
                        p = p.parent();
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
        return out;
    }

    public static NOptional<NaruAgentProfile> find(NaruSession session, String nameOrPath) {
        if (NBlankable.isBlank(nameOrPath)) {
            return NOptional.ofNamedEmpty("agent profile");
        }
        String key = nameOrPath.trim();
        if (key.endsWith(".md") && (key.startsWith("/") || key.startsWith(".") || key.contains("/"))) {
            NPath direct = NPath.of(key);
            if (!direct.isAbsolute()) {
                NPath base = session == null ? null : session.sessionDir();
                if (base != null) direct = base.resolve(key).normalize();
            }
            if (direct.isRegularFile()) {
                NPath p = direct.toAbsolute().normalize();
                String id = p.name();
                if (id.endsWith(".md")) id = id.substring(0, id.length() - 3);
                NaruAgentProfile profile = parse(p, id);
                if (profile != null) return NOptional.of(profile);
            }
        }
        Map<String, NaruAgentProfile> all = discover(session);
        NaruAgentProfile exact = all.get(key);
        if (exact != null) return NOptional.of(exact);
        // a bare name also matches a nested id's leaf when it is unique
        NaruAgentProfile match = null;
        for (Map.Entry<String, NaruAgentProfile> e : all.entrySet()) {
            if (e.getKey().endsWith("/" + key)) {
                if (match != null) return NOptional.ofNamedEmpty("ambiguous agent profile " + key);
                match = e.getValue();
            }
        }
        return match == null ? NOptional.ofNamedEmpty("agent profile " + key) : NOptional.of(match);
    }

    public static NOptional<NaruAgentProfile> findForFile(NaruSession session, NPath filepile, String fallbackName) {
        if (filepile == null) return NOptional.ofNamedEmpty("agent profile");
        NaruAgentProfile p = parse(filepile, fallbackName);
        return p == null ? NOptional.ofNamedEmpty("agent profile") : NOptional.of(p);
    }

    private static void scanRoot(NPath root, Map<String, NaruAgentProfile> out) {
        if (root == null || !root.isDirectory()) return;
        try {
            List<NPath> files = new ArrayList<>();
            collect(root, files);
            files.sort((a, b) -> a.toString().compareTo(b.toString()));
            for (NPath file : files) {
                String rel = root.relativize(file).orNull();
                if (rel == null) continue;
                rel = rel.replace('\\', '/');
                String name = rel.endsWith(".md") ? rel.substring(0, rel.length() - 3) : rel;
                NaruAgentProfile p = parse(file, name);
                if (p != null) out.put(p.name(), p);
            }
        } catch (RuntimeException ignored) {
        }
    }

    private static void collect(NPath dir, List<NPath> out) {
        try {
            for (NPath child : dir.list()) {
                if (child.isDirectory()) {
                    collect(child, out);
                } else if (child.isRegularFile() && child.name().endsWith(".md")) {
                    out.add(child);
                }
            }
        } catch (RuntimeException ignored) {
        }
    }

    private static NPath configHome() {
        String xdg = System.getenv("XDG_CONFIG_HOME");
        if (!NBlankable.isBlank(xdg)) {
            return NPath.of(xdg);
        }
        return NPath.ofUserHome().resolve(".config");
    }

    /** Parse one markdown agent file. Returns null only for unreadable files. */
    public static NaruAgentProfile parse(NPath file, String fallbackName) {
        try {
            String text = file.readString(StandardCharsets.UTF_8);
            if (text == null) return null;
            String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
            Map<String, String> meta = new LinkedHashMap<>();
            List<NaruAgentProfile.Permission> perms = new ArrayList<>();
            String body = normalized;
            if (normalized.startsWith("---\n") || normalized.equals("---")) {
                int end = normalized.indexOf("\n---", 4);
                if (end < 0) end = normalized.indexOf("\n...", 4);
                if (end > 0) {
                    String header = normalized.substring(4, end);
                    body = normalized.substring(Math.min(normalized.length(), end + 4));
                    parseFrontMatter(header, meta, perms);
                }
            }
            String name = meta.getOrDefault("name", fallbackName);
            if (NBlankable.isBlank(name)) {
                name = file.name().endsWith(".md")
                        ? file.name().substring(0, file.name().length() - 3) : file.name();
            }
            String system = meta.get("system");
            if (NBlankable.isBlank(system)) {
                system = body.trim();
            } else {
                // an explicit system field plus a body: keep both, system first
                String b = body.trim();
                if (!b.isEmpty() && !b.equals(system.trim())) {
                    system = system.trim() + "\n\n" + b;
                }
            }
            String desc = meta.get("description");
            String mode = meta.get("mode");
            if (NBlankable.isBlank(mode)) mode = "primary";
            String model = meta.get("model");
            boolean hidden = Boolean.parseBoolean(String.valueOf(meta.get("hidden")).trim());
            return new NaruAgentProfile(name.trim(), desc, mode.trim().toLowerCase(Locale.ROOT),
                    NBlankable.isBlank(model) ? null : model.trim(),
                    NBlankable.isBlank(system) ? null : system,
                    hidden, List.copyOf(perms), file.toAbsolute().normalize());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void parseFrontMatter(String header, Map<String, String> meta,
                                         List<NaruAgentProfile.Permission> perms) {
        String[] lines = header.split("\n", -1);
        boolean inPermissions = false;
        Map<String, String> current = null;
        for (String raw : lines) {
            if (raw.trim().isEmpty() || raw.trim().startsWith("#")) continue;
            int indent = 0;
            while (indent < raw.length() && raw.charAt(indent) == ' ') indent++;
            String s = raw.trim();
            if (inPermissions) {
                if (s.startsWith("-")) {
                    if (current != null) addPermission(perms, current);
                    current = new LinkedHashMap<>();
                    String rest = s.substring(1).trim();
                    if (!rest.isEmpty()) {
                        int c = rest.indexOf(':');
                        if (c > 0) {
                            current.put(rest.substring(0, c).trim(), unquote(rest.substring(c + 1).trim()));
                        }
                    }
                    continue;
                }
                if (current != null && s.contains(":") && indent > 0) {
                    int c = s.indexOf(':');
                    current.put(s.substring(0, c).trim(), unquote(s.substring(c + 1).trim()));
                    continue;
                }
                if (current != null) addPermission(perms, current);
                current = null;
                inPermissions = false;
            }
            if (s.equalsIgnoreCase("permissions:")) {
                inPermissions = true;
                continue;
            }
            int c = s.indexOf(':');
            if (c > 0) {
                String key = s.substring(0, c).trim();
                String val = unquote(s.substring(c + 1).trim());
                if (!key.isEmpty()) meta.put(key, val);
            }
        }
        if (current != null) addPermission(perms, current);
    }

    private static void addPermission(List<NaruAgentProfile.Permission> perms, Map<String, String> m) {
        String action = m.get("action");
        String resource = m.getOrDefault("resource", "*");
        String effect = m.getOrDefault("effect", "ask");
        if (!NBlankable.isBlank(action)) {
            perms.add(new NaruAgentProfile.Permission(action, resource, effect));
        }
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
}
