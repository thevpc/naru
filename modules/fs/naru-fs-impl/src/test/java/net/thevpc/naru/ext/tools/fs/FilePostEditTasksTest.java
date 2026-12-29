package net.thevpc.naru.ext.tools.fs;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NElementWriter;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FilePostEditTasksTest {
    @BeforeAll
    static void requireNuts() {
        Nuts.require();
    }

    private static NaruTask task(PathLike dir) {
        NPath root = dir == null ? NPath.ofTempFolder("naru-post-edit-" + System.nanoTime()) : dir.path;
        NaruWorkspace agent = NaruWorkspace.of();
        agent.projectDirectory(root);
        NaruSession s = agent.newSession()
                .sessionDir(root)
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(false)
                .sessionListener(null)
                .directiveFilter(null)
                .toolFilter(null)
                .tagFilter(null)
                .build();
        NaruTask task = s.newTask(NaruTaskSpec.of());
        task.setWorkingDir(root);
        return task;
    }

    private record PathLike(NPath path) {
    }

    @Test
    void formatterRunsBeforeDiagnosticsAndOutputIsFedBack() {
        NaruTask task = task(null);
        task.setTaskEnv(FilePostEditTasks.FORMAT_COMMANDS,
                NElementReader.ofJson().read("{\"txt\":\"sed -i 's/foo/FOO/' {file}\"}"));
        task.setTaskEnv(FilePostEditTasks.DIAGNOSTICS_COMMANDS,
                NElementReader.ofJson().read("{\"txt\":\"grep -n FOO {file} || true\"}"));

        String result = FileToolHelper.fileWrite(task, "sample.txt", "foo\nbar\n", null);
        assertTrue(result.startsWith("Wrote file successfully."), result);
        assertTrue(result.contains("Auto-formatted sample.txt"), result);
        assertTrue(result.contains("Diagnostics for sample.txt"), result);
        assertTrue(result.contains("1:FOO"), result);
        assertTrue(task.resolve("sample.txt").readString().contains("FOO"));
        assertFalse(task.resolve("sample.txt").readString().contains("foo"));
    }

    @Test
    void enabledFalseSkipsConfiguredCommands() {
        NaruTask task = task(null);
        task.setTaskEnv(FilePostEditTasks.FORMAT_COMMANDS,
                NElementReader.ofJson().read("{\"txt\":\"sed -i 's/foo/FOO/' {file}\"}"));
        task.setTaskEnv(FilePostEditTasks.DIAGNOSTICS_COMMANDS,
                NElementReader.ofJson().read("{\"txt\":\"echo SHOULD-NOT-APPEAR\"}"));
        task.setTaskEnv(FilePostEditTasks.FORMAT_ENABLED, NElement.of(false));
        task.setTaskEnv(FilePostEditTasks.DIAGNOSTICS_ENABLED, NElement.of(false));

        String result = FileToolHelper.fileWrite(task, "sample.txt", "foo\n", null);
        assertFalse(result.contains("Auto-formatted"), result);
        assertFalse(result.contains("SHOULD-NOT-APPEAR"), result);
        assertTrue(task.resolve("sample.txt").readString().contains("foo"));
    }

    @Test
    void realLspServerPublishesDiagnosticsAfterWrite() throws Exception {
        NaruTask task = task(null);
        String javaBin = java.nio.file.Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path");
        if (classpath == null || classpath.isBlank()) classpath = System.getProperty("java.class.path");
        NObjectElement server = NElement.ofObjectBuilder()
                .set("command", javaBin)
                .set("args", NElement.ofStringArray("-cp", classpath, FakeLspServer.class.getName()))
                .set("languageId", "plaintext")
                .set("timeoutSeconds", 15)
                .build();
        task.setTaskEnv(FilePostEditTasks.LSP_COMMANDS_KEY,
                NElement.ofObjectBuilder().set("txt", server).build());

        String result = FileToolHelper.fileWrite(task, "sample.txt", "first line\nsecond line\n", null);
        assertTrue(result.contains("LSP diagnostics for sample.txt"), result);
        assertTrue(result.contains("sample.txt:2:3: error[test](E42): bad token"), result);
    }

    /** Minimal stdio LSP server used by the LSP adapter test. */
    public static final class FakeLspServer {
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
                if ("initialize".equals(method)) {
                    send(out, "{\"jsonrpc\":\"2.0\",\"id\":" + id
                            + ",\"result\":{\"capabilities\":{}}}");
                } else if ("textDocument/didOpen".equals(method)) {
                    String uri = find(msg, "\"uri\"\\s*:\\s*\"([^\"]+)\"");
                    send(out, "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/publishDiagnostics\","
                            + "\"params\":{\"uri\":\"" + uri.replace("\\", "\\\\").replace("\"", "\\\"") + "\","
                            + "\"diagnostics\":[{\"range\":{\"start\":{\"line\":1,\"character\":2},"
                            + "\"end\":{\"line\":1,\"character\":5}},\"severity\":1,\"code\":\"E42\","
                            + "\"source\":\"test\",\"message\":\"bad token\"}]}}");
                } else if ("shutdown".equals(method)) {
                    send(out, "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":null}");
                } else if ("exit".equals(method)) {
                    break;
                }
            }
        }

        private static String find(String text, String regex) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(regex).matcher(text);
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

    @Test
    void mapMatchesExtensionAndWildcard() {
        NaruTask task = task(null);
        task.setTaskEnv(FilePostEditTasks.FORMAT_COMMANDS,
                NElementReader.ofJson().read("{\"*.java\":\"format-java\",\"*\":\"format-any\"}"));
        NPath javaFile = task.resolve("Main.java");
        NPath txtFile = task.resolve("notes.txt");
        assertTrue("format-java".equals(FilePostEditTasks.commandFor(task, FilePostEditTasks.FORMAT_COMMANDS, javaFile)));
        assertTrue("format-any".equals(FilePostEditTasks.commandFor(task, FilePostEditTasks.FORMAT_COMMANDS, txtFile)));
    }
}
