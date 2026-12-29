package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.access.NaruAccessDecision;
import net.thevpc.naru.api.access.NaruAccessGuard;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruResource;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.elem.NPairElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.util.NBlankable;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Named external references (OpenCode's {@code references} configuration block).
 *
 * <p>A reference is a named alias for a local directory or file outside the project, e.g.
 * {@code references: { docs: { path: "../product-docs", description: "Product docs" } }}.
 * Descriptions are delivered to the model as system context with the resolved path so the
 * file tools can read them; the normal access policy is still checked, so a denied path is
 * not advertised.
 */
public final class ExternalReferences {

    public static final String CONFIG_KEY = "references";
    public static final String CONFIG_ALT_KEY = "naru.references";

    public record Reference(String alias, NPath path, String description) {
    }

    private ExternalReferences() {
    }

    public static List<Reference> discover(NaruTask task) {
        if (task == null) return List.of();
        NaruSession session = task.session();
        if (session == null) return List.of();
        Map<String, NElement> merged = new LinkedHashMap<>();
        collect(session, CONFIG_KEY, merged);
        collect(session, CONFIG_ALT_KEY, merged);
        List<Reference> out = new ArrayList<>();
        NPath base = session.sessionDir();
        for (Map.Entry<String, NElement> e : merged.entrySet()) {
            String alias = e.getKey();
            if (NBlankable.isBlank(alias)) continue;
            NElement value = e.getValue();
            String pathText = null;
            String desc = null;
            String remoteUrl = null;
            String ref = null;
            boolean refresh = false;
            if (value != null && value.isAnyString()) {
                String raw = value.asStringValue().orNull();
                if (raw != null && raw.trim().startsWith("git:")) {
                    remoteUrl = raw.trim().substring("git:".length()).trim();
                    if (remoteUrl.startsWith("git+")) remoteUrl = remoteUrl.substring(4);
                } else {
                    pathText = raw;
                }
                if (pathText != null && looksLikeRemoteGit(pathText.trim())) {
                    remoteUrl = pathText.trim();
                    pathText = null;
                }
            } else if (value != null) {
                NObjectElement o = value.asObject().orNull();
                if (o != null) {
                    pathText = o.getStringValue("path").orNull();
                    desc = o.getStringValue("description").orNull();
                    remoteUrl = firstNonBlank(
                            o.getStringValue("url").orNull(),
                            o.getStringValue("git").orNull(),
                            o.getStringValue("repository").orNull(),
                            o.getStringValue("repo").orNull(),
                            o.getStringValue("remote").orNull());
                    ref = firstNonBlank(
                            o.getStringValue("ref").orNull(),
                            o.getStringValue("revision").orNull(),
                            o.getStringValue("branch").orNull(),
                            o.getStringValue("tag").orNull(),
                            o.getStringValue("commit").orNull());
                    refresh = o.getBooleanValue("refresh").orElse(false);
                    if (remoteUrl != null && remoteUrl.trim().startsWith("git:")) {
                        remoteUrl = remoteUrl.trim().substring("git:".length()).trim();
                    }
                    if (remoteUrl != null && remoteUrl.trim().startsWith("git+")) {
                        remoteUrl = remoteUrl.trim().substring(4);
                    }
                }
            }
            NPath path;
            if (!NBlankable.isBlank(remoteUrl)) {
                path = resolveRemote(task, base, alias, remoteUrl.trim(), ref, refresh);
                if (path == null) continue;
            } else {
                if (NBlankable.isBlank(pathText)) continue;
                String raw = pathText.trim();
                if (raw.startsWith("~/") || raw.equals("~")) {
                    path = NPath.ofUserHome().resolve(raw.length() > 2 ? raw.substring(2) : "");
                } else if (raw.startsWith("/") || raw.matches("^[A-Za-z]:[\\\\/].*")) {
                    path = NPath.of(raw);
                } else {
                    path = base == null ? NPath.of(raw) : base.resolve(raw);
                }
                path = path.toAbsolute().normalize();
                if (!path.exists()) continue;
            }
            NaruResourceType type = path.isDirectory() ? NaruResourceType.DIR : NaruResourceType.FILE;
            NaruResource resource = NaruResource.of(type, path.toString());
            NaruAccessDecision decision = NaruAccessGuard.check(task, resource, NaruAction.READ);
            if (!decision.allowed()) continue;
            out.add(new Reference(alias.trim(), path, NBlankable.isBlank(desc) ? null : desc.trim()));
        }
        return out;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) return null;
        for (String v : values) {
            if (!NBlankable.isBlank(v)) return v.trim();
        }
        return null;
    }

    private static boolean looksLikeRemoteGit(String raw) {
        if (NBlankable.isBlank(raw)) return false;
        String r = raw.trim().toLowerCase(Locale.ROOT);
        if (r.startsWith("git+")) r = r.substring(4);
        if (r.startsWith("git@") || r.startsWith("git://")) return true;
        if (r.startsWith("http://") || r.startsWith("https://") || r.startsWith("ssh://")) return true;
        return r.startsWith("file://");
    }

    /**
     * Checks a remote Git reference out into the session's local cache and returns the
     * checkout path. Network access to the remote URL is checked through the normal access
     * policy first, and the resulting checkout is checked as a local read by the caller.
     */
    private static NPath resolveRemote(NaruTask task, NPath sessionDir, String alias,
                                       String url, String ref, boolean refresh) {
        NaruResource urlResource = NaruResource.url(url);
        NaruAccessDecision network = NaruAccessGuard.check(task, urlResource, NaruAction.FETCH);
        if (!network.allowed()) {
            return null;
        }
        NPath root = sessionDir == null ? NPath.ofUserHome().resolve(".cache/naru/references")
                : sessionDir.resolve(".naru").resolve("local").resolve("references");
        String safeAlias = alias.replaceAll("[^A-Za-z0-9._-]+", "_");
        if (safeAlias.isBlank()) safeAlias = "ref";
        String hash = shortHash(url + "\n" + (ref == null ? "" : ref));
        NPath cache = root.resolve(safeAlias + "-" + hash).toAbsolute().normalize();
        java.nio.file.Path dir = cache.toFile().get().toPath();
        java.nio.file.Path parent = dir.getParent();
        try {
            if (parent != null) java.nio.file.Files.createDirectories(parent);
        } catch (Exception e) {
            return null;
        }
        boolean exists = java.nio.file.Files.isDirectory(dir.resolve(".git"));
        if (!exists) {
            if (java.nio.file.Files.exists(dir)) {
                try {
                    deleteTree(dir);
                } catch (Exception e) {
                    return null;
                }
            }
            if (!runGit(parent, 90, "clone", "--quiet", url, dir.toString())) {
                return null;
            }
        }
        if (refresh && exists) {
            runGit(dir, 60, "fetch", "--quiet", "--tags", "--force", "origin");
        }
        if (!NBlankable.isBlank(ref)) {
            if (refresh && exists) {
                runGit(dir, 60, "fetch", "--quiet", "origin", ref);
            }
            if (!runGit(dir, 60, "checkout", "--quiet", "--force", ref)) {
                if (runGit(dir, 60, "fetch", "--quiet", "origin", ref)) {
                    if (!runGit(dir, 60, "checkout", "--quiet", "--force", "FETCH_HEAD")) {
                        return null;
                    }
                } else {
                    return null;
                }
            }
        } else if (refresh && exists) {
            // fast-forward the tracking branch when the user asked for a fresh checkout
            if (!runGit(dir, 60, "reset", "--quiet", "--hard", "@{upstream}")) {
                runGit(dir, 60, "checkout", "--quiet", "--force", "FETCH_HEAD");
            }
        }
        return cache.exists() ? cache : null;
    }

    private static String shortHash(String text) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) sb.append(String.format("%02x", d[i]));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(text.hashCode());
        }
    }

    private static void deleteTree(java.nio.file.Path dir) throws Exception {
        try (java.util.stream.Stream<java.nio.file.Path> s = java.nio.file.Files.walk(dir)) {
            for (java.nio.file.Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) {
                java.nio.file.Files.deleteIfExists(p);
            }
        }
    }

    private static boolean runGit(java.nio.file.Path cwd, int timeoutSeconds, String... args) {
        if (cwd == null) return false;
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.addAll(java.util.Arrays.asList(args));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(cwd.toFile());
        pb.redirectErrorStream(true);
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");
        pb.environment().put("GIT_ASKPASS", "true");
        try {
            Process p = pb.start();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Thread drain = Thread.ofVirtual().start(() -> {
                try (InputStream in = p.getInputStream()) {
                    byte[] buf = new byte[2048];
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        synchronized (out) {
                            if (out.size() < 8192) out.write(buf, 0, Math.min(n, 8192 - out.size()));
                        }
                    }
                } catch (Exception ignored) {
                }
            });
            boolean finished = p.waitFor(Math.max(1, timeoutSeconds), TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                p.waitFor(2, TimeUnit.SECONDS);
            }
            drain.join(1000);
            return finished && p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static void collect(NaruSession session, String key, Map<String, NElement> out) {
        NElement el = NaruTaskConfig.find(session, key).orNull();
        if (el == null || el.isNull()) return;
        NObjectElement obj = el.asObject().orNull();
        if (obj == null) return;
        for (NPairElement pair : obj.namedPairs()) {
            String alias = pair.key().asStringValue().orNull();
            if (!NBlankable.isBlank(alias)) {
                out.put(alias.trim(), pair.value());
            }
        }
    }

    public static String render(List<Reference> refs) {
        if (refs == null || refs.isEmpty()) return null;
        StringBuilder sb = new StringBuilder("### EXTERNAL REFERENCES:\n");
        for (Reference r : refs) {
            sb.append("- ").append(r.alias()).append(": ").append(r.path());
            if (r.description() != null) {
                sb.append(" — ").append(r.description());
            }
            sb.append('\n');
        }
        sb.append("Use these paths with the file tools when the task refers to the named reference.");
        return sb.toString();
    }
}
