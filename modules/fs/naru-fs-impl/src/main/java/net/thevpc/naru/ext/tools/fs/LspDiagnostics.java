package net.thevpc.naru.ext.tools.fs;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.elem.NArrayElement;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NElementWriter;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.util.NBlankable;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Persistent Language Server Protocol client plus the post-edit diagnostics hook.
 *
 * <p>Configured through {@code naru.fs.lsp.commands} (or {@code naru.fs.lsp.servers}):
 * an extension/glob map to a command string or
 * {@code {command,args,languageId,timeoutSeconds,initializationOptions}}. One language
 * server process is kept per session/root/command and reused by diagnostics and the
 * {@code lsp_*} tools (hover, definition, references, completions, code actions), so the
 * model gets real protocol features rather than spawning a server per request.
 */
final class LspDiagnostics {

    static final String ENABLED = "naru.fs.lsp.enabled";
    static final String COMMANDS = "naru.fs.lsp.commands";
    static final String SERVERS = "naru.fs.lsp.servers";
    static final String TIMEOUT = "naru.fs.lsp.timeoutSeconds";

    private static final int MAX_OUTPUT_CHARS = 6_000;
    private static final Map<NaruSession, Map<String, LspSession>> SESSIONS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<String, LspSession> SESSIONLESS =
            Collections.synchronizedMap(new LinkedHashMap<>());

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(LspDiagnostics::closeAll, "naru-lsp-shutdown"));
    }

    private LspDiagnostics() {
    }

    static String diagnose(NaruTask task, NPath path) {
        if (task == null || path == null) return "";
        NElement config = serverConfig(task, path);
        if (config == null || config.isNull()) return "";
        ServerConfig server = parseServer(task, config);
        if (server == null) return "\nLSP diagnostics for " + path.name()
                + ": invalid server configuration (expected a command string or {command,args}).";
        try {
            LspSession session = session(task, path, server, server.timeoutSeconds());
            List<Diagnostic> diagnostics = session.diagnose(path.toFile().get().toPath(), server.timeoutSeconds());
            if (diagnostics.isEmpty()) return "";
            StringBuilder sb = new StringBuilder("\nLSP diagnostics for ").append(path.name()).append(":\n");
            int count = 0;
            for (Diagnostic d : diagnostics) {
                String line = d.render(path.name());
                if (sb.length() + line.length() + 1 > MAX_OUTPUT_CHARS) {
                    sb.append("... [LSP diagnostics truncated]\n");
                    break;
                }
                sb.append(line).append('\n');
                count++;
            }
            return count == 0 ? "" : sb.toString().stripTrailing();
        } catch (Exception e) {
            return "\nLSP diagnostics unavailable for " + path.name() + ": " + shortMessage(e);
        }
    }

    /** Resolve and return the persistent server for a task/file. */
    static LspSession sessionFor(NaruTask task, NPath path) throws Exception {
        NElement config = serverConfig(task, path);
        if (config == null || config.isNull()) {
            throw new IllegalStateException("no LSP server configured for " + path.name()
                    + " (set " + COMMANDS + "/" + SERVERS + " or install a supported language server)");
        }
        ServerConfig server = parseServer(task, config);
        if (server == null) throw new IllegalStateException("invalid LSP server configuration for " + path.name());
        return session(task, path, server, server.timeoutSeconds());
    }

    private static NElement serverConfig(NaruTask task, NPath path) {
        NElement config = FilePostEditTasks.configuredValue(task, COMMANDS, path);
        if (config == null) config = FilePostEditTasks.configuredValue(task, SERVERS, path);
        if (config == null || config.isNull()) {
            try {
                String auto = LspAutoDiscovery.commandFor(task, path.toFile().get().toPath());
                if (auto != null) config = NElement.of(auto);
            } catch (RuntimeException ignored) {
            }
        }
        return config;
    }

    private static LspSession session(NaruTask task, NPath path, ServerConfig cfg, int timeoutSeconds) throws Exception {
        String root = task.workingDir() == null ? path.parent().toString() : task.workingDir().toString();
        String key = String.join("\u0000", cfg.command()) + "|" + cfg.languageId() + "|" + root;
        Map<String, LspSession> map;
        NaruSession s = task.session();
        if (s != null) {
            synchronized (SESSIONS) {
                map = SESSIONS.computeIfAbsent(s, k -> new LinkedHashMap<>());
            }
        } else {
            map = SESSIONLESS;
        }
        synchronized (map) {
            LspSession existing = map.get(key);
            if (existing != null && existing.alive()) {
                existing.ensureInitialized(cfg, root, timeoutSeconds);
                return existing;
            }
            if (existing != null) existing.close();
            LspSession created = LspSession.start(cfg, root);
            try {
                created.ensureInitialized(cfg, root, timeoutSeconds);
            } catch (Exception e) {
                created.close();
                throw e;
            }
            map.put(key, created);
            return created;
        }
    }

    static void closeSession(NaruSession session) {
        if (session == null) return;
        Map<String, LspSession> map;
        synchronized (SESSIONS) {
            map = SESSIONS.remove(session);
        }
        if (map != null) {
            synchronized (map) {
                for (LspSession s : map.values()) s.close();
                map.clear();
            }
        }
    }

    static void closeAll() {
        synchronized (SESSIONS) {
            for (Map<String, LspSession> m : SESSIONS.values()) {
                synchronized (m) {
                    for (LspSession s : m.values()) s.close();
                    m.clear();
                }
            }
            SESSIONS.clear();
        }
        synchronized (SESSIONLESS) {
            for (LspSession s : SESSIONLESS.values()) s.close();
            SESSIONLESS.clear();
        }
    }

    private static String shortMessage(Exception e) {
        String m = e.getMessage();
        if (m == null || m.isBlank()) m = e.toString();
        return m.length() > 500 ? m.substring(0, 500) + "…" : m;
    }

    record ServerConfig(List<String> command, String languageId, int timeoutSeconds,
                        NElement initializationOptions, Path cwd) {
    }

    private static ServerConfig parseServer(NaruTask task, NElement value) {
        String commandText = value.asStringValue().orNull();
        NObjectElement o = value.asObject().orNull();
        List<String> command = new ArrayList<>();
        String languageId = null;
        int timeout = NaruTaskConfig.getPositiveInt(task, TIMEOUT, 10);
        NElement init = null;
        if (commandText != null) {
            command.addAll(splitCommand(commandText));
        } else if (o != null) {
            String cmd = o.getStringValue("command").orNull();
            if (NBlankable.isBlank(cmd)) return null;
            NElement argsEl = o.get("args").orNull();
            List<String> args = new ArrayList<>();
            if (argsEl != null && argsEl.isAnyArray()) {
                for (NElement a : argsEl.asArray().get()) a.asStringValue().ifPresent(args::add);
            }
            if (args.isEmpty()) command.addAll(splitCommand(cmd));
            else {
                command.add(cmd.trim());
                command.addAll(args);
            }
            languageId = o.getStringValue("languageId").orNull();
            timeout = o.getIntValue("timeoutSeconds").orElse(timeout);
            init = o.get("initializationOptions").orNull();
        } else {
            return null;
        }
        if (command.isEmpty()) return null;
        Path cwd = null;
        try {
            cwd = task.workingDir().toFile().get().toPath();
        } catch (RuntimeException ignored) {
        }
        return new ServerConfig(command, languageId, Math.max(1, timeout), init, cwd);
    }

    private static List<String> splitCommand(String command) {
        List<String> out = new ArrayList<>();
        if (command == null) return out;
        StringBuilder cur = new StringBuilder();
        boolean single = false, doub = false;
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (c == '\'' && !doub) single = !single;
            else if (c == '"' && !single) doub = !doub;
            else if (Character.isWhitespace(c) && !single && !doub) {
                if (cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
            } else if (c == '\\' && !single && i + 1 < command.length()) {
                cur.append(command.charAt(++i));
            } else cur.append(c);
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private static String languageIdFor(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        int dot = n.lastIndexOf('.');
        String ext = dot >= 0 ? n.substring(dot + 1) : n;
        return switch (ext) {
            case "java" -> "java";
            case "kt", "kts" -> "kotlin";
            case "py" -> "python";
            case "js", "mjs", "cjs" -> "javascript";
            case "ts", "tsx" -> "typescript";
            case "jsx" -> "javascriptreact";
            case "go" -> "go";
            case "rs" -> "rust";
            case "c", "h" -> "c";
            case "cc", "cpp", "cxx", "hpp" -> "cpp";
            case "cs" -> "csharp";
            case "rb" -> "ruby";
            case "php" -> "php";
            case "swift" -> "swift";
            case "json" -> "json";
            case "yaml", "yml" -> "yaml";
            case "xml" -> "xml";
            case "html", "htm" -> "html";
            case "css" -> "css";
            case "md" -> "markdown";
            default -> ext;
        };
    }

    private static String uriOf(Path path) {
        return path.toAbsolutePath().normalize().toUri().toString();
    }

    private static boolean sameUri(String a, String b) {
        try {
            String ua = java.net.URLDecoder.decode(a, StandardCharsets.UTF_8);
            String ub = java.net.URLDecoder.decode(b, StandardCharsets.UTF_8);
            if (ua.equals(ub)) return true;
            return Path.of(java.net.URI.create(a)).toAbsolutePath().normalize()
                    .equals(Path.of(java.net.URI.create(b)).toAbsolutePath().normalize());
        } catch (Exception e) {
            return a.equals(b);
        }
    }

    record Diagnostic(int line, int character, int severity, String message, String code, String source) {
        static Diagnostic parse(NObjectElement o) {
            NElement range = o.get("range").orNull();
            NObjectElement start = null;
            if (range != null) {
                NObjectElement r = range.asObject().orNull();
                if (r != null) start = r.getObject("start").orNull();
            }
            int line = start == null ? 0 : start.getIntValue("line").orElse(0);
            int ch = start == null ? 0 : start.getIntValue("character").orElse(0);
            int severity = o.getIntValue("severity").orElse(1);
            String message = o.getStringValue("message").orElse("diagnostic");
            NElement codeEl = o.get("code").orNull();
            String code = codeEl == null || codeEl.isNull() ? null
                    : codeEl.isAnyString() ? codeEl.asStringValue().orNull()
                    : NElementWriter.ofJson().formatPlain(codeEl);
            String source = o.getStringValue("source").orNull();
            return new Diagnostic(line, ch, severity, message, code, source);
        }

        String render(String fileName) {
            String sev = switch (severity) {
                case 1 -> "error";
                case 2 -> "warning";
                case 3 -> "info";
                case 4 -> "hint";
                default -> "diagnostic";
            };
            StringBuilder sb = new StringBuilder();
            sb.append(fileName).append(':').append(line + 1).append(':').append(character + 1)
                    .append(": ").append(sev);
            if (!NBlankable.isBlank(source)) sb.append('[').append(source).append(']');
            if (!NBlankable.isBlank(code)) sb.append('(').append(code).append(')');
            sb.append(": ").append(message == null ? "" : message);
            return sb.toString();
        }
    }

    private static final class LspConnection implements AutoCloseable {
        private record Incoming(NObjectElement message, String error) {
        }

        private final InputStream in;
        private final OutputStream out;
        private final LinkedBlockingQueue<Incoming> queue = new LinkedBlockingQueue<>();
        private final Thread reader;

        LspConnection(InputStream in, OutputStream out) {
            this.in = in;
            this.out = out;
            this.reader = Thread.ofVirtual().start(this::readLoop);
        }

        private void readLoop() {
            try (BufferedInputStream bin = new BufferedInputStream(in)) {
                while (true) {
                    int contentLength = -1;
                    while (true) {
                        String line = readLine(bin);
                        if (line == null) {
                            queue.offer(new Incoming(null, "language server closed stdout"));
                            return;
                        }
                        if (line.isEmpty()) break;
                        int colon = line.indexOf(':');
                        if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase("Content-Length")) {
                            contentLength = Integer.parseInt(line.substring(colon + 1).trim());
                        }
                    }
                    if (contentLength < 0) {
                        queue.offer(new Incoming(null, "language server sent a frame without Content-Length"));
                        return;
                    }
                    byte[] bytes = bin.readNBytes(contentLength);
                    if (bytes.length < contentLength) {
                        queue.offer(new Incoming(null, "language server truncated a message"));
                        return;
                    }
                    NElement parsed = NElementReader.ofJson().read(new String(bytes, StandardCharsets.UTF_8));
                    NObjectElement obj = parsed.asObject().orNull();
                    if (obj != null) queue.offer(new Incoming(obj, null));
                }
            } catch (Exception e) {
                queue.offer(new Incoming(null, e.getMessage() == null ? e.toString() : e.getMessage()));
            }
        }

        private static String readLine(InputStream in) throws Exception {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            while (true) {
                int b = in.read();
                if (b < 0) return buf.size() == 0 ? null : buf.toString(StandardCharsets.US_ASCII);
                if (b == '\n') {
                    byte[] arr = buf.toByteArray();
                    int len = arr.length;
                    if (len > 0 && arr[len - 1] == '\r') len--;
                    return new String(arr, 0, len, StandardCharsets.US_ASCII);
                }
                buf.write(b);
            }
        }

        NObjectElement next(long deadline) throws Exception {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) return null;
            Incoming in = queue.poll(remaining, TimeUnit.NANOSECONDS);
            if (in == null) return null;
            if (in.error() != null) throw new IllegalStateException(in.error());
            return in.message();
        }

        void sendRequest(int id, String method, NElement params) throws Exception {
            write(NElement.ofObjectBuilder()
                    .set("jsonrpc", "2.0").set("id", id).set("method", method)
                    .set("params", params == null ? NElement.ofNull() : params).build());
        }

        void sendNotification(String method, NElement params) throws Exception {
            write(NElement.ofObjectBuilder()
                    .set("jsonrpc", "2.0").set("method", method)
                    .set("params", params == null ? NElement.ofNull() : params).build());
        }

        void sendResult(NElement id, Object result) throws Exception {
            write(NElement.ofObjectBuilder()
                    .set("jsonrpc", "2.0").set("id", id)
                    .set("result", result == null ? NElement.ofNull()
                            : result instanceof NElement el ? el : NElement.of(result)).build());
        }

        private void write(NObjectElement message) throws Exception {
            byte[] bytes = NElementWriter.ofJson().formatPlain(message).getBytes(StandardCharsets.UTF_8);
            synchronized (out) {
                out.write(("Content-Length: " + bytes.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                out.write(bytes);
                out.flush();
            }
        }

        @Override
        public void close() {
            try {
                out.close();
            } catch (Exception ignored) {
            }
            try {
                in.close();
            } catch (Exception ignored) {
            }
            reader.interrupt();
        }
    }

    /** One persistent language-server process. */
    static final class LspSession implements AutoCloseable {
        private final ServerConfig config;
        private final String root;
        private final Process process;
        private final LspConnection conn;
        private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        private final Set<String> opened = new LinkedHashSet<>();
        private final Map<String, Integer> versions = new LinkedHashMap<>();
        private final List<DiagnosticEvent> diagnosticEvents = new ArrayList<>();
        private int nextId = 1;
        private long nextDiagSeq = 1;
        private boolean initialized;
        private boolean closed;

        private LspSession(ServerConfig config, String root, Process process) {
            this.config = config;
            this.root = root;
            this.process = process;
            this.conn = new LspConnection(process.getInputStream(), process.getOutputStream());
            Thread.ofVirtual().start(() -> {
                try (InputStream in = process.getErrorStream()) {
                    byte[] buf = new byte[2048];
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        synchronized (stderr) {
                            if (stderr.size() < 16 * 1024) stderr.write(buf, 0, Math.min(n, 16 * 1024 - stderr.size()));
                        }
                    }
                } catch (Exception ignored) {
                }
            });
        }

        static LspSession start(ServerConfig cfg, String root) throws Exception {
            ProcessBuilder pb = new ProcessBuilder(cfg.command());
            if (cfg.cwd() != null && Files.isDirectory(cfg.cwd())) pb.directory(cfg.cwd().toFile());
            pb.redirectErrorStream(false);
            return new LspSession(cfg, root, pb.start());
        }

        ServerConfig config() {
            return config;
        }

        String rootUri() {
            return Path.of(root).toAbsolutePath().normalize().toUri().toString();
        }

        boolean alive() {
            return !closed && process.isAlive();
        }

        synchronized void ensureInitialized(ServerConfig cfg, String root, int timeoutSeconds) throws Exception {
            if (initialized) return;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(Math.max(1, timeoutSeconds));
            var initParams = NElement.ofObjectBuilder()
                    .set("processId", NElement.ofNull())
                    .set("clientInfo", NElement.ofObjectBuilder().set("name", "naru").set("version", "1.2").build())
                    .set("rootUri", rootUri())
                    .set("rootPath", root)
                    .set("workspaceFolders", NElement.ofArrayBuilder()
                            .add(NElement.ofObjectBuilder().set("uri", rootUri()).set("name", "workspace").build())
                            .build())
                    .set("capabilities", NElement.ofObjectBuilder()
                            .set("textDocument", NElement.ofObjectBuilder()
                                    .set("synchronization", NElement.ofObjectBuilder().set("didSave", true).build())
                                    .set("publishDiagnostics", NElement.ofObjectBuilder().build())
                                    .set("hover", NElement.ofObjectBuilder().set("contentFormat",
                                            NElement.ofStringArray("markdown", "plaintext")).build())
                                    .set("definition", NElement.ofObjectBuilder().set("linkSupport", true).build())
                                    .set("references", NElement.ofObjectBuilder().build())
                                    .set("completion", NElement.ofObjectBuilder()
                                            .set("completionItem", NElement.ofObjectBuilder()
                                                    .set("snippetSupport", false).build()).build())
                                    .set("codeAction", NElement.ofObjectBuilder()
                                            .set("codeActionLiteralSupport", NElement.ofObjectBuilder()
                                                    .set("codeActionKind", NElement.ofObjectBuilder()
                                                            .set("valueSet", NElement.ofStringArray("quickfix", "refactor", "source")).build())
                                                    .build())
                                            .build())
                                    .build())
                            .set("workspace", NElement.ofObjectBuilder()
                                    .set("configuration", true)
                                    .set("workspaceFolders", true)
                                    .set("applyEdit", true)
                                    .build())
                            .build());
            if (cfg.initializationOptions() != null) initParams.set("initializationOptions", cfg.initializationOptions());
            NObjectElement initResponse = sendRequestAndWait("initialize", initParams.build(), deadline);
            NElement error = initResponse.get("error").orNull();
            if (error != null && !error.isNull()) {
                throw new IllegalStateException("initialize error: " + NElementWriter.ofJson().formatPlain(error));
            }
            conn.sendNotification("initialized", NElement.ofObjectBuilder().build());
            initialized = true;
        }

        synchronized List<Diagnostic> diagnose(Path file, int timeoutSeconds) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(Math.max(1, timeoutSeconds));
            String path = file.toAbsolutePath().normalize().toString();
            syncDocument(file, deadline);
            String uri = uriOf(file);
            long startSeq = diagnosticEvents.isEmpty() ? 0 : diagnosticEvents.get(diagnosticEvents.size() - 1).seq();
            // The document sync may already have been processed; also accept an event emitted
            // during sync if no prior event exists for this URI, so check after sync as well.
            while (System.nanoTime() < deadline) {
                NObjectElement msg = conn.next(deadline);
                if (msg == null) break;
                if (handleServerMessage(msg, deadline)) continue;
                NObjectElement found = acceptDiagnostics(msg, uri, startSeq);
                if (found != null) {
                    List<Diagnostic> out = new ArrayList<>();
                    NElement diags = found.get("diagnostics").orNull();
                    if (diags != null && diags.asArray().isPresent()) {
                        for (NElement d : diags.asArray().get().children()) {
                            NObjectElement o = d.asObject().orNull();
                            if (o != null) out.add(Diagnostic.parse(o));
                        }
                    }
                    return out;
                }
            }
            return List.of();
        }

        /** Synchronize the file content with the server (didOpen first time, didChange after). */
        synchronized void syncDocument(Path file, long deadline) throws Exception {
            String uri = uriOf(file);
            String text = Files.readString(file.toAbsolutePath().normalize(), StandardCharsets.UTF_8);
            if (!opened.contains(uri)) {
                int version = 1;
                versions.put(uri, version);
                opened.add(uri);
                conn.sendNotification("textDocument/didOpen", NElement.ofObjectBuilder()
                        .set("textDocument", NElement.ofObjectBuilder()
                                .set("uri", uri)
                                .set("languageId", config.languageId() != null ? config.languageId()
                                        : languageIdFor(file.getFileName().toString()))
                                .set("version", version)
                                .set("text", text)
                                .build())
                        .build());
            } else {
                int version = versions.getOrDefault(uri, 1) + 1;
                versions.put(uri, version);
                conn.sendNotification("textDocument/didChange", NElement.ofObjectBuilder()
                        .set("textDocument", NElement.ofObjectBuilder().set("uri", uri).set("version", version).build())
                        .set("contentChanges", NElement.ofArrayBuilder()
                                .add(NElement.ofObjectBuilder().set("text", text).build()).build())
                        .build());
            }
        }

        private NObjectElement acceptDiagnostics(NObjectElement msg, String uri, long startSeq) {
            if (!"textDocument/publishDiagnostics".equals(msg.getStringValue("method").orNull())) return null;
            NObjectElement params = msg.getObject("params").orNull();
            if (params == null) return null;
            String got = params.getStringValue("uri").orNull();
            if (got == null || !sameUri(got, uri)) return null;
            return params;
        }

        private NObjectElement sendRequestAndWait(String method, NElement params, long deadline) throws Exception {
            int id = nextId++;
            conn.sendRequest(id, method, params);
            while (System.nanoTime() < deadline) {
                NObjectElement msg = conn.next(deadline);
                if (msg == null) break;
                if (handleServerMessage(msg, deadline)) continue;
                String idText = msg.getStringValue("id").orNull();
                if (idText != null && idText.equals(String.valueOf(id))) return msg;
                recordNotification(msg);
            }
            throw new IllegalStateException("language server did not answer " + method + " before timeout");
        }

        /** Send one protocol request and return its `result` element (or error payload). */
        synchronized NElement request(String method, NElement params, int timeoutSeconds) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(Math.max(1, timeoutSeconds));
            // Drain pending notifications into caches; diagnostics are recorded while waiting.
            int id = nextId++;
            conn.sendRequest(id, method, params);
            while (System.nanoTime() < deadline) {
                NObjectElement msg = conn.next(deadline);
                if (msg == null) break;
                if (handleServerMessage(msg, deadline)) continue;
                String idText = msg.getStringValue("id").orNull();
                if (idText != null && idText.equals(String.valueOf(id))) {
                    NElement error = msg.get("error").orNull();
                    if (error != null && !error.isNull()) {
                        throw new IllegalStateException(method + " failed: " + NElementWriter.ofJson().formatPlain(error));
                    }
                    return msg.get("result").orNull();
                }
                recordNotification(msg);
            }
            throw new IllegalStateException("language server did not answer " + method + " before timeout");
        }

        private void recordNotification(NObjectElement msg) {
            if ("textDocument/publishDiagnostics".equals(msg.getStringValue("method").orNull())) {
                NObjectElement params = msg.getObject("params").orNull();
                if (params != null) {
                    diagnosticEvents.add(new DiagnosticEvent(nextDiagSeq++, params));
                    if (diagnosticEvents.size() > 64) diagnosticEvents.remove(0);
                }
            }
        }

        /** Reply to server→client requests so a server waiting on capability replies can proceed. */
        private boolean handleServerMessage(NObjectElement msg, long deadline) throws Exception {
            String method = msg.getStringValue("method").orNull();
            NElement id = msg.get("id").orNull();
            if (method == null || id == null || id.isNull()) {
                recordNotification(msg);
                return false;
            }
            Object result = null;
            if ("workspace/workspaceFolders".equals(method)) {
                result = NElement.ofArrayBuilder()
                        .add(NElement.ofObjectBuilder().set("uri", rootUri()).set("name", "workspace").build())
                        .build();
            } else if ("workspace/configuration".equals(method)) {
                int count = 1;
                NElement params = msg.get("params").orNull();
                if (params != null) {
                    NObjectElement p = params.asObject().orNull();
                    NElement items = p == null ? null : p.get("items").orNull();
                    if (items != null && items.isAnyArray()) count = items.asArray().get().children().size();
                }
                var arr = NElement.ofArrayBuilder();
                for (int i = 0; i < count; i++) arr.add(NElement.ofNull());
                result = arr.build();
            } else if ("workspace/applyEdit".equals(method)) {
                // Code-action edits are applied explicitly by the lsp_apply_code_action path;
                // server-initiated edits are declined so a background request cannot write files.
                result = NElement.ofObjectBuilder().set("applied", false).build();
            }
            conn.sendResult(id, result);
            return true;
        }

        private record DiagnosticEvent(long seq, NObjectElement params) {
        }

        synchronized boolean aliveCheck() {
            return alive();
        }

        synchronized NElement resultOrNull(String method, NElement params, int timeoutSeconds) throws Exception {
            try {
                return request(method, params, timeoutSeconds);
            } catch (RuntimeException e) {
                throw e;
            }
        }

        synchronized int diagSeq() {
            return (int) (diagnosticEvents.isEmpty() ? 0 : diagnosticEvents.get(diagnosticEvents.size() - 1).seq());
        }

        synchronized List<Diagnostic> latestDiagnostics(String uri) {
            for (int i = diagnosticEvents.size() - 1; i >= 0; i--) {
                NObjectElement params = diagnosticEvents.get(i).params();
                if (sameUri(uri, params.getStringValue("uri").orElse(""))) {
                    List<Diagnostic> out = new ArrayList<>();
                    NElement diags = params.get("diagnostics").orNull();
                    if (diags != null && diags.asArray().isPresent()) {
                        for (NElement d : diags.asArray().get().children()) {
                            NObjectElement o = d.asObject().orNull();
                            if (o != null) out.add(Diagnostic.parse(o));
                        }
                    }
                    return out;
                }
            }
            return List.of();
        }

        @Override
        public synchronized void close() {
            if (closed) return;
            closed = true;
            try {
                int id = nextId++;
                conn.sendRequest(id, "shutdown", NElement.ofNull());
            } catch (Exception ignored) {
            }
            try {
                conn.sendNotification("exit", NElement.ofNull());
            } catch (Exception ignored) {
            }
            try {
                conn.close();
            } catch (Exception ignored) {
            }
            process.destroy();
            try {
                if (!process.waitFor(1, TimeUnit.SECONDS)) process.destroyForcibly();
            } catch (InterruptedException e) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
            }
        }
    }
}
