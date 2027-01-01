package net.thevpc.naru.ext.tools.fs;

import net.thevpc.naru.api.access.NaruAccessDecision;
import net.thevpc.naru.api.access.NaruAccessGuard;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruResource;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.model.NaruToolDefinition;
import net.thevpc.naru.api.model.NaruToolDefinitionFunction;
import net.thevpc.naru.api.registry.DefaultNaruTool;
import net.thevpc.naru.api.registry.NaruToolCallContext;
import net.thevpc.naru.api.registry.NaruToolParameter;
import net.thevpc.naru.api.registry.NaruToolTags;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.ext.tools.fs.LspDiagnostics.LspSession;
import net.thevpc.nuts.elem.NArrayElement;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementReader;
import net.thevpc.nuts.elem.NElementWriter;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.text.NText;
import net.thevpc.nuts.util.NBlankable;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Model-facing LSP features backed by persistent language-server processes. */
final class LspTools {
    private LspTools() {
    }

    private abstract static class Base extends DefaultNaruTool {
        private final String description;
        private final String[] extraTags;

        Base(String name, String description, String... extraTags) {
            super(name, tags(extraTags));
            this.description = description;
            this.extraTags = extraTags;
        }

        private static String[] tags(String... extraTags) {
            List<String> all = new ArrayList<>();
            all.add(NaruToolTags.FILE_SYSTEM);
            if (extraTags != null) {
                for (String t : extraTags) if (t != null && !all.contains(t)) all.add(t);
            }
            return all.toArray(new String[0]);
        }

        @Override
        public NText getDescription(NaruTask task) {
            return NText.ofPlain(description);
        }

        String run(NaruToolCallContext context, Body body) {
            try {
                String pathArg = context.stringArg("path").orNull();
                if (NBlankable.isBlank(pathArg)) return "Error: path is required";
                NPath path = context.task().resolve(pathArg.trim());
                String denied = NaruFsGuard.deny(context.task(), path, NaruAction.READ);
                if (denied != null) return denied;
                if (!path.isRegularFile()) return "Error: file not found: " + path;
                LspSession session = LspDiagnostics.sessionFor(context.task(), path);
                int timeout = Math.max(1, session.config().timeoutSeconds());
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeout);
                session.syncDocument(path.toFile().get().toPath(), deadline);
                return body.run(context.task(), path, session, timeout);
            } catch (Exception e) {
                return "Error: LSP request failed: " + shortMessage(e);
            }
        }

        interface Body {
            String run(NaruTask task, NPath path, LspSession session, int timeout) throws Exception;
        }
    }

    private static String shortMessage(Exception e) {
        String m = e.getMessage();
        if (m == null || m.isBlank()) m = e.toString();
        return m.length() > 500 ? m.substring(0, 500) + "…" : m;
    }

    private static int lineArg(NaruToolCallContext c) {
        int v = c.intArg("line").orElse(1);
        return Math.max(1, v);
    }

    private static int charArg(NaruToolCallContext c) {
        int v = c.intArg("character").orElse(1);
        return Math.max(1, v);
    }

    private static NElement position(int line, int character) {
        return NElement.ofObjectBuilder()
                .set("line", Math.max(0, line - 1))
                .set("character", Math.max(0, character - 1))
                .build();
    }

    private static NElement textDocument(NPath path) {
        return NElement.ofObjectBuilder()
                .set("uri", path.toAbsolute().toFile().get().toPath().toUri().toString())
                .build();
    }

    static final class HoverTool extends Base {
        HoverTool() {
            super("lsp_hover", "Ask the configured language server for hover/type information at a 1-based line and character.");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("path", "File path", true).build(),
                    NaruToolParameter.integer("line", "1-based line number", true).build(),
                    NaruToolParameter.integer("character", "1-based column number", true).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            return run(context, (task, path, session, timeout) -> {
                NElement result = session.request("textDocument/hover", NElement.ofObjectBuilder()
                        .set("textDocument", textDocument(path))
                        .set("position", position(lineArg(context), charArg(context)))
                        .build(), timeout);
                String text = hoverText(result);
                return text.isBlank() ? "No hover information." : text;
            });
        }
    }

    static final class DefinitionTool extends Base {
        DefinitionTool() {
            super("lsp_definition", "Find the definition location(s) for the symbol at a 1-based line and character.");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("path", "File path", true).build(),
                    NaruToolParameter.integer("line", "1-based line number", true).build(),
                    NaruToolParameter.integer("character", "1-based column number", true).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            return run(context, (task, path, session, timeout) -> {
                NElement result = session.request("textDocument/definition", NElement.ofObjectBuilder()
                        .set("textDocument", textDocument(path))
                        .set("position", position(lineArg(context), charArg(context)))
                        .build(), timeout);
                List<String> locs = locations(result);
                return locs.isEmpty() ? "No definitions found." : String.join("\n", locs);
            });
        }
    }

    static final class ReferencesTool extends Base {
        ReferencesTool() {
            super("lsp_references", "Find references to the symbol at a 1-based line and character.");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("path", "File path", true).build(),
                    NaruToolParameter.integer("line", "1-based line number", true).build(),
                    NaruToolParameter.integer("character", "1-based column number", true).build(),
                    NaruToolParameter.bool("include_declaration", "Include the declaration itself (default true)", false).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            return run(context, (task, path, session, timeout) -> {
                boolean include = context.booleanArg("include_declaration").orElse(true);
                NElement result = session.request("textDocument/references", NElement.ofObjectBuilder()
                        .set("textDocument", textDocument(path))
                        .set("position", position(lineArg(context), charArg(context)))
                        .set("context", NElement.ofObjectBuilder().set("includeDeclaration", include).build())
                        .build(), timeout);
                List<String> locs = locations(result);
                return locs.isEmpty() ? "No references found." : String.join("\n", locs);
            });
        }
    }

    static final class CompletionsTool extends Base {
        CompletionsTool() {
            super("lsp_completions", "Request completion suggestions from the language server at a 1-based line and character.");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("path", "File path", true).build(),
                    NaruToolParameter.integer("line", "1-based line number", true).build(),
                    NaruToolParameter.integer("character", "1-based column number", true).build(),
                    NaruToolParameter.integer("limit", "Maximum suggestions (default 40)", false).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            return run(context, (task, path, session, timeout) -> {
                int limit = Math.max(1, Math.min(200, context.intArg("limit").orElse(40)));
                NElement result = session.request("textDocument/completion", NElement.ofObjectBuilder()
                        .set("textDocument", textDocument(path))
                        .set("position", position(lineArg(context), charArg(context)))
                        .set("context", NElement.ofObjectBuilder().set("triggerKind", 1).build())
                        .build(), timeout);
                if (result == null || result.isNull()) return "No completions.";
                NArrayElement items = result.isAnyArray() ? result.asArray().get()
                        : result.asObject().map(o -> o.getArray("items").orNull()).orElse(null);
                if (items == null) return "No completions.";
                StringBuilder sb = new StringBuilder();
                int n = 0;
                for (NElement item : items.children()) {
                    if (n >= limit) break;
                    NObjectElement o = item.asObject().orNull();
                    if (o == null) continue;
                    String label = o.getStringValue("label").orElse("");
                    if (label.isBlank()) continue;
                    String detail = o.getStringValue("detail").orElse("");
                    String insert = o.getStringValue("insertText").orNull();
                    if (NBlankable.isBlank(insert)) insert = label;
                    String kind = o.getStringValue("kind").orNull();
                    sb.append("- ").append(label);
                    if (!detail.isBlank()) sb.append(" — ").append(detail);
                    if (kind != null && !kind.isBlank()) sb.append(" [kind ").append(kind).append(']');
                    if (!insert.equals(label)) sb.append(" -> ").append(insert);
                    sb.append('\n');
                    n++;
                }
                return n == 0 ? "No completions." : sb.toString().stripTrailing();
            });
        }
    }

    static final class CodeActionsTool extends Base {
        CodeActionsTool() {
            super("lsp_code_actions", "List language-server code actions for a range (defaults to the position at line/character).");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("path", "File path", true).build(),
                    NaruToolParameter.integer("line", "1-based line number", true).build(),
                    NaruToolParameter.integer("character", "1-based column number", true).build(),
                    NaruToolParameter.integer("end_line", "Optional 1-based end line", false).build(),
                    NaruToolParameter.integer("end_character", "Optional 1-based end column", false).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            return run(context, (task, path, session, timeout) -> {
                NElement result = codeActions(session, path, lineArg(context), charArg(context),
                        context.intArg("end_line").orElse(lineArg(context)),
                        context.intArg("end_character").orElse(charArg(context)), timeout);
                List<String> titles = new ArrayList<>();
                if (result != null && result.isAnyArray()) {
                    for (NElement item : result.asArray().get().children()) {
                        NObjectElement o = item.asObject().orNull();
                        if (o == null) continue;
                        String title = o.getStringValue("title").orElse("");
                        if (!title.isBlank()) {
                            String kind = o.getStringValue("kind").orElse("");
                            titles.add("- " + title + (kind.isBlank() ? "" : " [" + kind + "]")
                                    + (Boolean.TRUE.equals(o.getBooleanValue("isPreferred").orNull()) ? " (preferred)" : ""));
                        }
                    }
                }
                return titles.isEmpty() ? "No code actions available." : String.join("\n", titles);
            });
        }
    }

    static final class ApplyCodeActionTool extends Base {
        ApplyCodeActionTool() {
            super("lsp_apply_code_action", "Apply a language-server code action matching the given title, with write-permission checks.", NaruToolTags.WRITE);
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("path", "File path", true).build(),
                    NaruToolParameter.integer("line", "1-based line number", true).build(),
                    NaruToolParameter.integer("character", "1-based column number", true).build(),
                    NaruToolParameter.string("title", "Exact code-action title to apply", true).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            return run(context, (task, path, session, timeout) -> {
                String title = context.stringArg("title").orNull();
                if (NBlankable.isBlank(title)) return "Error: title is required";
                NElement result = codeActions(session, path, lineArg(context), charArg(context),
                        lineArg(context), charArg(context), timeout);
                NObjectElement selected = null;
                if (result != null && result.isAnyArray()) {
                    for (NElement item : result.asArray().get().children()) {
                        NObjectElement o = item.asObject().orNull();
                        if (o != null && title.trim().equals(o.getStringValue("title").orElse(""))) {
                            selected = o;
                            break;
                        }
                    }
                }
                if (selected == null) return "No code action titled '" + title + "'.";
                int applied = 0;
                NElement edit = selected.get("edit").orNull();
                if (edit != null && !edit.isNull()) {
                    String denied = applyWorkspaceEdit(task, edit);
                    if (denied != null) return denied;
                    applied++;
                }
                NObjectElement command = selected.getObject("command").orNull();
                if (command != null) {
                    String cmd = command.getStringValue("command").orNull();
                    if (!NBlankable.isBlank(cmd)) {
                        session.request("workspace/executeCommand", NElement.ofObjectBuilder()
                                .set("command", cmd)
                                .set("arguments", command.get("arguments").orNull() == null ? NElement.ofArrayBuilder().build()
                                        : command.get("arguments").orNull())
                                .build(), timeout);
                        applied++;
                    }
                }
                return applied == 0 ? "Code action had no editable changes or command." : "Applied code action: " + title;
            });
        }
    }

    static final class DiagnosticsTool extends Base {
        DiagnosticsTool() {
            super("lsp_diagnostics", "Run configured LSP diagnostics on a file without editing it.");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("path", "File path", true).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            try {
                String pathArg = context.stringArg("path").orNull();
                if (NBlankable.isBlank(pathArg)) return "Error: path is required";
                NPath path = context.task().resolve(pathArg.trim());
                String denied = NaruFsGuard.deny(context.task(), path, NaruAction.READ);
                if (denied != null) return denied;
                if (!path.isRegularFile()) return "Error: file not found: " + path;
                String result = LspDiagnostics.diagnose(context.task(), path);
                return result.isBlank() ? "No LSP diagnostics." : result.strip();
            } catch (Exception e) {
                return "Error: LSP diagnostics failed: " + shortMessage(e);
            }
        }
    }

    private static NElement codeActions(LspSession session, NPath path, int line, int character,
                                        int endLine, int endChar, int timeout) throws Exception {
        NElement diagnostics = NElement.ofArrayBuilder().build();
        return session.request("textDocument/codeAction", NElement.ofObjectBuilder()
                .set("textDocument", textDocument(path))
                .set("range", NElement.ofObjectBuilder()
                        .set("start", position(line, character))
                        .set("end", position(endLine, endChar))
                        .build())
                .set("context", NElement.ofObjectBuilder().set("diagnostics", diagnostics).build())
                .build(), timeout);
    }

    private static String hoverText(NElement result) {
        if (result == null || result.isNull()) return "";
        NObjectElement o = result.asObject().orNull();
        NElement contents = o == null ? result : o.get("contents").orNull();
        if (contents == null || contents.isNull()) return "";
        if (contents.isAnyString()) return contents.asStringValue().orElse("");
        NObjectElement co = contents.asObject().orNull();
        if (co != null && (co.getStringValue("value").isPresent() || co.getStringValue("kind").isPresent())) {
            return co.getStringValue("value").orElse("");
        }
        if (contents.isAnyArray()) {
            StringBuilder sb = new StringBuilder();
            for (NElement item : contents.asArray().get().children()) {
                String t = item.asStringValue().orNull();
                if (t == null) {
                    NObjectElement io = item.asObject().orNull();
                    if (io != null) t = io.getStringValue("value").orNull();
                }
                if (!NBlankable.isBlank(t)) {
                    if (sb.length() > 0) sb.append("\n\n");
                    sb.append(t);
                }
            }
            return sb.toString();
        }
        return "";
    }

    private static List<String> locations(NElement result) {
        List<String> out = new ArrayList<>();
        if (result == null || result.isNull()) return out;
        List<NElement> items = new ArrayList<>();
        if (result.isAnyArray()) {
            items.addAll(result.asArray().get().children());
        } else {
            items.add(result);
        }
        for (NElement item : items) {
            NObjectElement o = item.asObject().orNull();
            if (o == null) continue;
            String uri = o.getStringValue("uri").orNull();
            NObjectElement range = o.getObject("range").orNull();
            if (range == null) {
                NObjectElement target = o.getObject("targetUri").orNull();
                if (target != null) {
                    uri = target.getStringValue("uri").orNull();
                    if (uri == null) uri = target.getStringValue("targetUri").orNull();
                }
                range = o.getObject("targetRange").orNull();
                if (range == null) range = o.getObject("targetSelectionRange").orNull();
            }
            if (uri == null) continue;
            int line = 1;
            int ch = 1;
            if (range != null) {
                NObjectElement start = range.getObject("start").orNull();
                if (start != null) {
                    line = start.getIntValue("line").orElse(0) + 1;
                    ch = start.getIntValue("character").orElse(0) + 1;
                }
            }
            out.add(fileName(uri) + ":" + line + ":" + ch);
        }
        return out;
    }

    private static String fileName(String uri) {
        try {
            return Path.of(URI.create(uri)).toString();
        } catch (Exception e) {
            return uri;
        }
    }

    /** Apply a WorkspaceEdit's text edits after checking every target file's WRITE permission. */
    private static String applyWorkspaceEdit(NaruTask task, NElement editEl) throws Exception {
        NObjectElement edit = editEl.asObject().orNull();
        if (edit == null) return "Error: invalid workspace edit";
        List<FileEdits> files = new ArrayList<>();
        NObjectElement changes = edit.getObject("changes").orNull();
        if (changes != null) {
            for (var pair : changes.namedPairs()) {
                String uri = pair.key().asStringValue().orNull();
                if (uri != null) files.add(new FileEdits(uri, pair.value()));
            }
        }
        NElement docChanges = edit.get("documentChanges").orNull();
        if (docChanges != null && docChanges.isAnyArray()) {
            for (NElement item : docChanges.asArray().get().children()) {
                NObjectElement dc = item.asObject().orNull();
                if (dc == null) continue;
                NObjectElement td = dc.getObject("textDocument").orNull();
                String uri = td == null ? null : td.getStringValue("uri").orNull();
                NElement edits = dc.get("edits").orNull();
                if (uri != null && edits != null) files.add(new FileEdits(uri, edits));
            }
        }
        if (files.isEmpty()) return null;
        // check permissions first so a rejected edit applies nothing
        for (FileEdits fe : files) {
            Path path = pathOf(fe.uri());
            if (path == null) return "Error: unsupported edit URI " + fe.uri();
            NPath np = NPath.of(path);
            NaruResource res = NaruResource.of(NaruResourceType.FILE, np.toString());
            NaruAccessDecision d = NaruAccessGuard.check(task, res, NaruAction.WRITE);
            if (!d.allowed()) return NaruAccessGuard.denyMessage(task, res, NaruAction.WRITE, d);
        }
        for (FileEdits fe : files) {
            Path path = pathOf(fe.uri());
            if (path == null) continue;
            String content = Files.readString(path, StandardCharsets.UTF_8);
            List<TextEdit> edits = parseEdits(fe.edits(), content);
            edits.sort(Comparator.comparingInt((TextEdit e) -> e.start()).reversed());
            for (TextEdit e : edits) {
                if (e.start() < 0 || e.end() < e.start() || e.end() > content.length()) continue;
                content = content.substring(0, e.start()) + e.newText() + content.substring(e.end());
            }
            Files.writeString(path, content, StandardCharsets.UTF_8);
        }
        return null;
    }

    private record FileEdits(String uri, NElement edits) {
    }

    private record TextEdit(int start, int end, String newText) {
    }

    private static Path pathOf(String uri) {
        try {
            return Path.of(URI.create(uri));
        } catch (Exception e) {
            return null;
        }
    }

    private static List<TextEdit> parseEdits(NElement editsEl, String content) {
        List<TextEdit> out = new ArrayList<>();
        if (editsEl == null || !editsEl.isAnyArray()) return out;
        for (NElement item : editsEl.asArray().get().children()) {
            NObjectElement o = item.asObject().orNull();
            if (o == null) continue;
            NObjectElement range = o.getObject("range").orNull();
            if (range == null) continue;
            NObjectElement start = range.getObject("start").orNull();
            NObjectElement end = range.getObject("end").orNull();
            if (start == null || end == null) continue;
            int s = offset(content, start.getIntValue("line").orElse(0), start.getIntValue("character").orElse(0));
            int e = offset(content, end.getIntValue("line").orElse(0), end.getIntValue("character").orElse(0));
            String text = o.getStringValue("newText").orElse("");
            out.add(new TextEdit(s, e, text));
        }
        return out;
    }

    private static int offset(String content, int line, int character) {
        int l = 0;
        int idx = 0;
        while (l < line && idx < content.length()) {
            char ch = content.charAt(idx);
            if (ch == '\n') l++;
            idx++;
        }
        int col = 0;
        while (col < character && idx < content.length() && content.charAt(idx) != '\n' && content.charAt(idx) != '\r') {
            idx++;
            col++;
        }
        return idx;
    }
}
