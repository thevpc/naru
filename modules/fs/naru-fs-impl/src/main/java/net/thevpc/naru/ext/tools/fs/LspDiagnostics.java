package net.thevpc.naru.ext.tools.fs;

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
import java.util.List;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Runs a real Language Server Protocol server over stdio after a file edit and returns
 * the {@code textDocument/publishDiagnostics} it emits for that file.
 *
 * <p>Configure through {@code naru.fs.lsp.commands} (or {@code naru.fs.lsp.servers}):
 * a command string or a map of extension/glob to either a command string or an object:
 * <pre>
 * naru.fs.lsp.commands: {
 *   "java": { "command": "jdtls", "args": [], "languageId": "java", "timeoutSeconds": 15 }
 * }
 * </pre>
 * The adapter speaks JSON-RPC 2.0 with Content-Length framing: initialize/initialized,
 * didOpen, publishDiagnostics, shutdown/exit. It is one-shot per edited file and bounded
 * by a timeout so a hung language server cannot freeze the tool loop.
 */
final class LspDiagnostics {

    static final String ENABLED = "naru.fs.lsp.enabled";
    static final String COMMANDS = "naru.fs.lsp.commands";
    static final String SERVERS = "naru.fs.lsp.servers";
    static final String TIMEOUT = "naru.fs.lsp.timeoutSeconds";

    private static final int MAX_OUTPUT_CHARS = 6_000;

    private LspDiagnostics() {
    }

    static String diagnose(NaruTask task, NPath path) {
        if (task == null || path == null) return "";
        NElement config = FilePostEditTasks.configuredValue(task, COMMANDS, path);
        if (config == null) config = FilePostEditTasks.configuredValue(task, SERVERS, path);
        if (config == null || config.isNull()) return "";
        ServerConfig server = parseServer(task, config);
        if (server == null) return "\nLSP diagnostics for " + path.name()
                + ": invalid server configuration (expected a command string or {command,args}).";
        try {
            List<Diagnostic> diagnostics = run(task, path, server);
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
            if (count == 0) return "";
            return sb.toString().stripTrailing();
        } catch (Exception e) {
            return "\nLSP diagnostics unavailable for " + path.name() + ": " + shortMessage(e);
        }
    }

    private static String shortMessage(Exception e) {
        String m = e.getMessage();
        if (m == null || m.isBlank()) m = e.toString();
        return m.length() > 500 ? m.substring(0, 500) + "…" : m;
    }

    private record ServerConfig(List<String> command, String languageId, int timeoutSeconds,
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
                for (NElement a : argsEl.asArray().get()) {
                    a.asStringValue().ifPresent(args::add);
                }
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
            if (c == '\'' && !doub) {
                single = !single;
            } else if (c == '"' && !single) {
                doub = !doub;
            } else if (Character.isWhitespace(c) && !single && !doub) {
                if (cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
            } else if (c == '\\' && !single && i + 1 < command.length()) {
                cur.append(command.charAt(++i));
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private static List<Diagnostic> run(NaruTask task, NPath path, ServerConfig cfg) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cfg.command());
        if (cfg.cwd() != null && Files.isDirectory(cfg.cwd())) pb.directory(cfg.cwd().toFile());
        pb.redirectErrorStream(false);
        Process process = pb.start();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        Thread errReader = Thread.ofVirtual().start(() -> {
            try (InputStream in = process.getErrorStream()) {
                byte[] buf = new byte[2048];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    synchronized (stderr) {
                        if (stderr.size() < 16 * 1024) {
                            stderr.write(buf, 0, Math.min(n, 16 * 1024 - stderr.size()));
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        });
        LspConnection conn = new LspConnection(process.getInputStream(), process.getOutputStream());
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(cfg.timeoutSeconds());
            String root = task.workingDir() == null ? path.parent().toString() : task.workingDir().toString();
            String rootUri = NPath.of(root).toAbsolute().toFile().get().toPath().toUri().toString();
            String fileUri = path.toAbsolute().toFile().get().toPath().toUri().toString();
            String text = Files.readString(path.toFile().get().toPath(), StandardCharsets.UTF_8);
            String languageId = cfg.languageId() != null ? cfg.languageId() : languageIdFor(path.name());

            var initParams = NElement.ofObjectBuilder()
                    .set("processId", NElement.ofNull())
                    .set("clientInfo", NElement.ofObjectBuilder().set("name", "naru").set("version", "1.2").build())
                    .set("rootUri", rootUri)
                    .set("rootPath", root)
                    .set("workspaceFolders", NElement.ofArrayBuilder()
                            .add(NElement.ofObjectBuilder().set("uri", rootUri).set("name", "workspace").build())
                            .build())
                    .set("capabilities", NElement.ofObjectBuilder()
                            .set("textDocument", NElement.ofObjectBuilder()
                                    .set("synchronization", NElement.ofObjectBuilder().set("didSave", true).build())
                                    .set("publishDiagnostics", NElement.ofObjectBuilder().build())
                                    .build())
                            .set("workspace", NElement.ofObjectBuilder()
                                    .set("configuration", true)
                                    .set("workspaceFolders", true)
                                    .build())
                            .build());
            if (cfg.initializationOptions() != null) {
                initParams.set("initializationOptions", cfg.initializationOptions());
            }
            conn.sendRequest(1, "initialize", initParams.build());
            NObjectElement initResponse = awaitResponse(conn, 1, deadline);
            NElement error = initResponse == null ? null : initResponse.get("error").orNull();
            if (error != null && !error.isNull()) {
                throw new IllegalStateException("initialize error: " + NElementWriter.ofJson().formatPlain(error));
            }
            conn.sendNotification("initialized", NElement.ofObjectBuilder().build());

            var didOpen = NElement.ofObjectBuilder()
                    .set("textDocument", NElement.ofObjectBuilder()
                            .set("uri", fileUri)
                            .set("languageId", languageId)
                            .set("version", 1)
                            .set("text", text)
                            .build())
                    .build();
            conn.sendNotification("textDocument/didOpen", didOpen);

            List<Diagnostic> diagnostics = new ArrayList<>();
            while (System.nanoTime() < deadline) {
                NObjectElement msg = conn.next(deadline);
                if (msg == null) break;
                if (handleServerMessage(conn, msg, rootUri)) continue;
                String method = msg.getStringValue("method").orNull();
                if (!"textDocument/publishDiagnostics".equals(method)) continue;
                NObjectElement params = msg.getObject("params").orNull();
                if (params == null) continue;
                String uri = params.getStringValue("uri").orNull();
                if (uri == null || !sameUri(uri, fileUri)) continue;
                NElement diags = params.get("diagnostics").orNull();
                if (diags != null && diags.asArray().isPresent()) {
                    for (NElement d : diags.asArray().get().children()) {
                        NObjectElement o = d.asObject().orNull();
                        if (o != null) diagnostics.add(Diagnostic.parse(o));
                    }
                }
                break;
            }
            try {
                conn.sendRequest(2, "shutdown", NElement.ofNull());
                awaitResponse(conn, 2, System.nanoTime() + TimeUnit.SECONDS.toNanos(2));
                conn.sendNotification("exit", NElement.ofNull());
            } catch (Exception ignored) {
            }
            return diagnostics;
        } catch (Exception e) {
            String err;
            synchronized (stderr) {
                err = stderr.toString(StandardCharsets.UTF_8).trim();
            }
            String message = e.getMessage() == null ? e.toString() : e.getMessage();
            if (!err.isBlank()) {
                if (err.length() > 600) err = err.substring(0, 600) + "…";
                message += " (stderr: " + err + ")";
            }
            throw new IllegalStateException(message, e);
        } finally {
            conn.close();
            process.destroy();
            try {
                if (!process.waitFor(1, TimeUnit.SECONDS)) process.destroyForcibly();
            } catch (InterruptedException e) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
            }
            try {
                errReader.join(500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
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

    private static NObjectElement awaitResponse(LspConnection conn, int id, long deadline) throws Exception {
        while (System.nanoTime() < deadline) {
            NObjectElement msg = conn.next(deadline);
            if (msg == null) break;
            if (handleServerMessage(conn, msg, null)) continue;
            String idText = msg.getStringValue("id").orNull();
            if (idText != null && idText.equals(String.valueOf(id))) return msg;
        }
        throw new IllegalStateException("language server did not answer request " + id + " before timeout");
    }

    /** Answer server→client requests with neutral results so the server can proceed. */
    private static boolean handleServerMessage(LspConnection conn, NObjectElement msg, String rootUri) throws Exception {
        String method = msg.getStringValue("method").orNull();
        NElement id = msg.get("id").orNull();
        if (method == null || id == null || id.isNull()) return false;
        Object result = null;
        if ("workspace/workspaceFolders".equals(method) && rootUri != null) {
            result = NElement.ofArrayBuilder()
                    .add(NElement.ofObjectBuilder().set("uri", rootUri).set("name", "workspace").build())
                    .build();
        } else if ("workspace/configuration".equals(method)) {
            int count = 1;
            NElement params = msg.get("params").orNull();
            if (params != null) {
                NObjectElement p = params.asObject().orNull();
                NElement items = p == null ? null : p.get("items").orNull();
                if (items != null && items.isAnyArray()) {
                    count = items.asArray().get().children().size();
                }
            }
            var arr = NElement.ofArrayBuilder();
            for (int i = 0; i < count; i++) arr.add(NElement.ofNull());
            result = arr.build();
        }
        conn.sendResult(id, result);
        return true;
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

    private record Diagnostic(int line, int character, int severity, String message, String code, String source) {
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

    /** Minimal Content-Length framed JSON-RPC connection. */
    private static final class LspConnection implements AutoCloseable {
        private record Incoming(NObjectElement message, String error) {
        }

        private final InputStream in;
        private final OutputStream out;
        private final LinkedBlockingQueue<Incoming> queue = new LinkedBlockingQueue<>();
        private final Thread reader;
        private int nextInternalId = 10_000;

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
                    String json = new String(bytes, StandardCharsets.UTF_8);
                    NElement parsed = NElementReader.ofJson().read(json);
                    NObjectElement obj = parsed.asObject().orNull();
                    if (obj != null) queue.offer(new Incoming(obj, null));
                }
            } catch (Exception e) {
                queue.offer(new Incoming(null, e.getMessage() == null ? e.toString() : e.getMessage()));
            }
        }

        private static String readLine(InputStream in) throws Exception {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            int prev = -1;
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
            NObjectElement req = NElement.ofObjectBuilder()
                    .set("jsonrpc", "2.0")
                    .set("id", id)
                    .set("method", method)
                    .set("params", params == null ? NElement.ofNull() : params)
                    .build();
            write(req);
        }

        void sendNotification(String method, NElement params) throws Exception {
            NObjectElement n = NElement.ofObjectBuilder()
                    .set("jsonrpc", "2.0")
                    .set("method", method)
                    .set("params", params == null ? NElement.ofNull() : params)
                    .build();
            write(n);
        }

        void sendResult(NElement id, Object result) throws Exception {
            NObjectElement resp = NElement.ofObjectBuilder()
                    .set("jsonrpc", "2.0")
                    .set("id", id)
                    .set("result", result == null ? NElement.ofNull()
                            : result instanceof NElement el ? el : NElement.of(result))
                    .build();
            write(resp);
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
}
