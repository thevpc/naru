package net.thevpc.naru.ext.tools.fs;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.registry.NaruToolCallContextImpl;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;

class LspToolsTest {

    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    @AfterEach
    void closeServers() {
        LspDiagnostics.closeAll();
    }

    private static NaruTask task(String ext) throws Exception {
        NPath root = NPath.ofTempFolder("naru-lsp-tools-" + System.nanoTime());
        NaruWorkspace ws = NaruWorkspace.of();
        ws.projectDirectory(root);
        NaruSession s = ws.newSession()
                .sessionDir(root)
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(false)
                .build();
        NaruTask task = s.newTask(NaruTaskSpec.of());
        task.setWorkingDir(root);
        String javaBin = java.nio.file.Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path");
        if (classpath == null || classpath.isBlank()) classpath = System.getProperty("java.class.path");
        NObjectElement server = NElement.ofObjectBuilder()
                .set("command", javaBin)
                .set("args", NElement.ofStringArray("-cp", classpath, FakeToolLspServer.class.getName()))
                .set("languageId", "plaintext")
                .set("timeoutSeconds", 15)
                .build();
        task.setTaskEnv(LspDiagnostics.COMMANDS,
                NElement.ofObjectBuilder().set(ext, server).build());
        return task;
    }

    private static String call(NaruTask task, net.thevpc.naru.api.registry.NaruTool tool, Map<String, Object> args) {
        Map<String, NElement> map = new HashMap<>();
        args.forEach((k, v) -> map.put(k, NElement.of(v)));
        return tool.execute(new NaruToolCallContextImpl(map, task));
    }

    @Test
    void persistentServerServesHoverDefinitionReferencesCompletionsAndCodeActions() throws Exception {
        NaruTask task = task("txt");
        NPath file = task.resolve("sample.txt");
        file.writeString("broken line\nsecond\n");

        String hover = call(task, new LspTools.HoverTool(), Map.of("path", "sample.txt", "line", 1, "character", 3));
        assertTrue(hover.contains("**int** value"), hover);

        String def = call(task, new LspTools.DefinitionTool(), Map.of("path", "sample.txt", "line", 1, "character", 3));
        assertTrue(def.contains("sample.txt:1:1"), def);

        String refs = call(task, new LspTools.ReferencesTool(), Map.of("path", "sample.txt", "line", 1, "character", 3));
        assertTrue(refs.contains("sample.txt:1:1"), refs);

        String completion = call(task, new LspTools.CompletionsTool(), Map.of("path", "sample.txt", "line", 1, "character", 3));
        assertTrue(completion.contains("foo"), completion);
        assertTrue(completion.contains("foo()"), completion);

        String actions = call(task, new LspTools.CodeActionsTool(), Map.of("path", "sample.txt", "line", 1, "character", 1));
        assertTrue(actions.contains("Fix thing"), actions);

        String applied = call(task, new LspTools.ApplyCodeActionTool(), Map.of(
                "path", "sample.txt", "line", 1, "character", 1, "title", "Fix thing"));
        assertTrue(applied.contains("Applied code action"), applied);
        assertTrue(file.readString().startsWith("fixed line"), file.readString());

        String diag = call(task, new LspTools.DiagnosticsTool(), Map.of("path", "sample.txt"));
        assertTrue(diag.contains("bad token"), diag);
    }

    /** Minimal persistent stdio LSP server implementing diagnostics plus request features. */
    public static final class FakeToolLspServer {
        public static void main(String[] args) throws Exception {
            BufferedInputStream in = new BufferedInputStream(System.in);
            OutputStream out = System.out;
            while (true) {
                int len = -1;
                String line;
                while ((line = readLine(in)) != null) {
                    if (line.isEmpty()) break;
                    int c = line.indexOf(':');
                    if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase("Content-Length")) {
                        len = Integer.parseInt(line.substring(c + 1).trim());
                    }
                }
                if (len < 0) break;
                byte[] body = in.readNBytes(len);
                if (body.length < len) break;
                String msg = new String(body, StandardCharsets.UTF_8);
                String method = find(msg, "\"method\"\\s*:\\s*\"([^\"]+)\"");
                String id = find(msg, "\"id\"\\s*:\\s*\"?([^\",}]+)\"?");
                String uri = find(msg, "\"uri\"\\s*:\\s*\"([^\"]+)\"");
                String safeUri = uri.replace("\\", "\\\\").replace("\"", "\\\"");
                switch (method) {
                    case "initialize" -> send(out, "{\"jsonrpc\":\"2.0\",\"id\":" + id
                            + ",\"result\":{\"capabilities\":{\"hoverProvider\":true,\"definitionProvider\":true,"
                            + "\"referencesProvider\":true,\"completionProvider\":{},\"codeActionProvider\":true}}}");
                    case "textDocument/didOpen", "textDocument/didChange" -> send(out,
                            "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/publishDiagnostics\",\"params\":{\"uri\":\""
                                    + safeUri + "\",\"diagnostics\":[{\"range\":{\"start\":{\"line\":0,\"character\":0},"
                                    + "\"end\":{\"line\":0,\"character\":5}},\"severity\":2,\"source\":\"test\","
                                    + "\"message\":\"bad token\"}]}}");
                    case "textDocument/hover" -> send(out, "{\"jsonrpc\":\"2.0\",\"id\":" + id
                            + ",\"result\":{\"contents\":{\"kind\":\"markdown\",\"value\":\"**int** value\"}}}");
                    case "textDocument/definition", "textDocument/references" -> send(out,
                            "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":[{\"uri\":\"" + safeUri
                                    + "\",\"range\":{\"start\":{\"line\":0,\"character\":0},"
                                    + "\"end\":{\"line\":0,\"character\":1}}}]}");
                    case "textDocument/completion" -> send(out, "{\"jsonrpc\":\"2.0\",\"id\":" + id
                            + ",\"result\":[{\"label\":\"foo\",\"detail\":\"method\",\"insertText\":\"foo()\"},{\"label\":\"bar\"}]}");
                    case "textDocument/codeAction" -> send(out, "{\"jsonrpc\":\"2.0\",\"id\":" + id
                            + ",\"result\":[{\"title\":\"Fix thing\",\"kind\":\"quickfix\",\"edit\":{\"changes\":{\""
                            + safeUri + "\":[{\"range\":{\"start\":{\"line\":0,\"character\":0},"
                            + "\"end\":{\"line\":0,\"character\":6}},\"newText\":\"fixed\"}]}}}]}");
                    case "workspace/executeCommand", "shutdown" -> send(out,
                            "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":null}");
                    case "exit" -> {
                        return;
                    }
                    default -> {
                        if (!id.isEmpty()) send(out, "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":null}");
                    }
                }
            }
        }

        private static String find(String text, String regex) {
            Matcher m = Pattern.compile(regex).matcher(text);
            return m.find() ? m.group(1) : "";
        }

        private static void send(OutputStream out, String json) throws Exception {
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            out.write(("Content-Length: " + bytes.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(bytes);
            out.flush();
        }

        private static String readLine(InputStream in) throws Exception {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            while (true) {
                int b = in.read();
                if (b < 0) return buf.size() == 0 ? null : buf.toString(StandardCharsets.US_ASCII);
                if (b == '\n') {
                    byte[] arr = buf.toByteArray();
                    int n = arr.length;
                    if (n > 0 && arr[n - 1] == '\r') n--;
                    return new String(arr, 0, n, StandardCharsets.US_ASCII);
                }
                buf.write(b);
            }
        }
    }
}
