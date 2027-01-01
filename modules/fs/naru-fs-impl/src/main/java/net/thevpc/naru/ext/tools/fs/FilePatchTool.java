package net.thevpc.naru.ext.tools.fs;

import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.model.NaruToolDefinition;
import net.thevpc.naru.api.model.NaruToolDefinitionFunction;
import net.thevpc.naru.api.registry.DefaultNaruTool;
import net.thevpc.naru.api.registry.NaruToolCallContext;
import net.thevpc.naru.api.registry.NaruToolParameter;
import net.thevpc.naru.api.registry.NaruToolTags;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.text.NText;
import net.thevpc.nuts.util.NBlankable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Applies a unified diff to one or more UTF-8 text files. Supports standard
 * {@code ---}/{@code +++} file headers, multiple files, file creation/deletion
 * via {@code /dev/null}, multiple hunks, dry-run previews, and headerless single
 * file patches when {@code path} is supplied.
 */
public class FilePatchTool extends DefaultNaruTool {

    private static final Pattern HUNK_HEADER =
            Pattern.compile("^@@\\s+-(\\d+)(?:,(\\d+))?\\s+\\+(\\d+)(?:,(\\d+))?\\s+@@.*$");

    public FilePatchTool() {
        super("file_apply_patch", new String[]{NaruToolTags.FILE_SYSTEM, NaruToolTags.WRITE});
    }

    @Override
    public NText getDescription(NaruTask task) {
        return NText.ofPlain("Apply a unified diff patch to text files. Supports multiple files, "
                + "context hunks, file creation/deletion via /dev/null, and dry=true previews. "
                + "When the patch has no ---/+++ headers, pass path for a single-file patch.");
    }

    @Override
    public NaruToolDefinition getDefinition(NaruTask task) {
        return new NaruToolDefinitionFunction(name(), getDescription(task),
                NaruToolParameter.string("patch", "Unified diff content to apply", true).build(),
                NaruToolParameter.string("path", "Optional target path for a headerless single-file patch, or to override the target of a single-file patch", false).build(),
                NaruToolParameter.bool("dry", "If true, validate and summarize the patch without writing files", false).build());
    }

    @Override
    public String execute(NaruToolCallContext context) {
        String path = context.stringArg("path")
                .orElseGet(() -> context.stringArg("filePath").orNull());
        return applyPatch(context.task(),
                context.stringArg("patch").orNull(),
                path,
                context.booleanArg("dry").orElse(false));
    }

    public static String applyPatch(NaruTask task, String patch, String singlePath, boolean dry) {
        if (task == null) return "ERROR: task is required.";
        if (NBlankable.isBlank(patch)) return "ERROR: 'patch' is required.";
        List<FilePatch> patches;
        try {
            patches = parse(patch, singlePath);
        } catch (PatchException e) {
            return "ERROR: invalid patch: " + e.getMessage();
        }
        if (patches.isEmpty()) return "ERROR: invalid patch: no file hunks found.";
        if (singlePath != null && !singlePath.isBlank()) {
            if (patches.size() > 1) {
                return "ERROR: 'path' override requires a single-file patch.";
            }
            FilePatch p = patches.get(0);
            String target = singlePath.trim();
            boolean create = p.oldPath() == null && p.newPath() != null;
            boolean delete = p.oldPath() != null && p.newPath() == null;
            patches = List.of(new FilePatch(create ? null : target, delete ? null : target, p.hunks()));
        }

        List<Change> changes = new ArrayList<>();
        try {
            for (FilePatch fp : patches) {
                changes.add(plan(task, fp));
            }
        } catch (PatchException e) {
            String msg = e.getMessage();
            return msg != null && msg.startsWith("ERROR:") ? msg : "ERROR: " + msg;
        }

        StringBuilder summary = new StringBuilder();
        summary.append(dry ? "DRY RUN SUCCESS: Would apply patch to " : "Applied patch to ")
                .append(changes.size()).append(changes.size() == 1 ? " file:" : " files:");
        for (Change c : changes) {
            summary.append("\n- ").append(c.displayPath).append(" (")
                    .append(c.action).append(", ").append(c.hunks).append(c.hunks == 1 ? " hunk)" : " hunks)");
        }
        if (dry) return summary.toString();

        StringBuilder output = new StringBuilder(summary);
        for (Change c : changes) {
            try {
                if (c.delete) {
                    c.path.delete();
                    if (c.path.exists()) {
                        return "ERROR: could not delete " + c.displayPath;
                    }
                } else {
                    c.path.mkParentDirs().writeString(c.content == null ? "" : c.content);
                    output.append(FilePostEditTasks.afterWrite(task, c.path));
                }
            } catch (Exception e) {
                return "ERROR applying patch to " + c.displayPath + ": " + e.getMessage();
            }
        }
        return output.toString();
    }

    private static Change plan(NaruTask task, FilePatch fp) {
        boolean create = fp.oldPath() == null;
        boolean delete = fp.newPath() == null;
        if (create && delete) {
            throw new PatchException("patch file entry has both old and new paths as /dev/null");
        }
        String targetName = delete ? fp.oldPath() : fp.newPath();
        if (NBlankable.isBlank(targetName)) {
            throw new PatchException("patch file entry has no target path");
        }
        NPath target = task.resolve(targetName);
        String denied = NaruFsGuard.deny(task, target, NaruAction.WRITE);
        if (denied != null) {
            throw new PatchException(denied);
        }
        if (target.exists() && target.isDirectory()) {
            throw new PatchException("target is a directory: " + targetName);
        }
        if (create && target.exists()) {
            throw new PatchException("file already exists for /dev/null creation: " + targetName);
        }
        if (!create && !target.exists()) {
            throw new PatchException("file not found: " + targetName);
        }
        String original = create ? "" : target.readString();
        SplitText split = splitText(original);
        List<String> before = create ? new ArrayList<>() : split.lines;
        List<String> after = applyHunks(targetName, before, fp.hunks());
        if (delete) {
            if (!after.isEmpty()) {
                throw new PatchException("deletion patch for " + targetName + " left content behind");
            }
            return new Change(target, targetName, "deleted", true, null, fp.hunks().size());
        }
        boolean newline = create ? true : split.trailingNewline;
        boolean sawOldNoNewline = false;
        boolean sawNewNoNewline = false;
        for (Hunk h : fp.hunks()) {
            sawOldNoNewline |= h.oldNoNewline;
            sawNewNoNewline |= h.newNoNewline;
        }
        if (sawNewNoNewline) {
            newline = false;
        } else if (sawOldNoNewline) {
            newline = true;
        }
        String content;
        if (after.isEmpty()) {
            content = "";
        } else {
            content = String.join("\n", after) + (newline ? "\n" : "");
        }
        String action = create ? "created" : "modified";
        return new Change(target, targetName, action, false, content, fp.hunks().size());
    }

    private static List<String> applyHunks(String fileName, List<String> original, List<Hunk> hunks) {
        List<String> out = new ArrayList<>();
        int cursor = 0;
        for (int hi = 0; hi < hunks.size(); hi++) {
            Hunk h = hunks.get(hi);
            int index;
            if (h.oldCount == 0) {
                if (h.oldStart < 0 || h.oldStart > original.size()) {
                    throw new PatchException("hunk " + (hi + 1) + " in " + fileName
                            + " starts past end of file (line " + h.oldStart + ")");
                }
                index = h.oldStart;
            } else {
                index = h.oldStart - 1;
            }
            if (index < cursor || index > original.size()) {
                throw new PatchException("hunk " + (hi + 1) + " in " + fileName
                        + " is out of order or out of range (line " + h.oldStart + ")");
            }
            while (cursor < index) {
                out.add(original.get(cursor++));
            }
            int pos = index;
            for (HunkLine hl : h.lines) {
                if (hl.op == ' ') {
                    if (pos >= original.size() || !original.get(pos).equals(hl.text)) {
                        throw new PatchException("context mismatch in " + fileName + " at original line " + (pos + 1));
                    }
                    out.add(hl.text);
                    pos++;
                } else if (hl.op == '-') {
                    if (pos >= original.size() || !original.get(pos).equals(hl.text)) {
                        throw new PatchException("deletion mismatch in " + fileName + " at original line " + (pos + 1));
                    }
                    pos++;
                } else if (hl.op == '+') {
                    out.add(hl.text);
                }
            }
            cursor = pos;
        }
        while (cursor < original.size()) {
            out.add(original.get(cursor++));
        }
        return out;
    }

    private static SplitText splitText(String text) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return new SplitText(lines, false);
        }
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        boolean trailing = normalized.endsWith("\n");
        if (trailing) normalized = normalized.substring(0, normalized.length() - 1);
        if (!normalized.isEmpty() || trailing) {
            lines.addAll(Arrays.asList(normalized.split("\n", -1)));
        }
        return new SplitText(lines, trailing);
    }

    private static List<FilePatch> parse(String patch, String singlePath) {
        String normalized = patch.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);
        List<FilePatch> out = new ArrayList<>();
        int i = 0;
        while (i < lines.length) {
            String line = lines[i];
            if (line.startsWith("--- ")) {
                if (i + 1 >= lines.length || !lines[i + 1].startsWith("+++ ")) {
                    throw new PatchException("--- header is not followed by +++ header");
                }
                String oldLabel = parseHeader(lines[i].substring(4));
                String newLabel = parseHeader(lines[i + 1].substring(4));
                boolean oldNull = "/dev/null".equals(oldLabel);
                boolean newNull = "/dev/null".equals(newLabel);
                String oldPath = oldNull ? null : normalizeHeaderPath(oldLabel, true);
                String newPath = newNull ? null : normalizeHeaderPath(newLabel, false);
                i += 2;
                List<Hunk> hunks = new ArrayList<>();
                while (i < lines.length) {
                    String l = lines[i];
                    if (l.startsWith("@@")) {
                        ParsedHunk ph = parseHunk(lines, i);
                        hunks.add(ph.hunk);
                        i = ph.next;
                    } else if (l.startsWith("--- ") || l.startsWith("diff --git ")) {
                        break;
                    } else {
                        i++;
                    }
                }
                if (hunks.isEmpty()) {
                    throw new PatchException("file entry " + (newPath == null ? oldPath : newPath) + " has no hunks");
                }
                out.add(new FilePatch(oldPath, newPath, hunks));
            } else if (line.startsWith("@@")) {
                if (NBlankable.isBlank(singlePath)) {
                    throw new PatchException("patch has hunks but no ---/+++ headers; pass 'path' for a single-file patch");
                }
                String target = normalizeHeaderPath(singlePath.trim(), false);
                List<Hunk> hunks = new ArrayList<>();
                while (i < lines.length && lines[i].startsWith("@@")) {
                    ParsedHunk ph = parseHunk(lines, i);
                    hunks.add(ph.hunk);
                    i = ph.next;
                }
                out.add(new FilePatch(target, target, hunks));
            } else {
                i++;
            }
        }
        return out;
    }

    private static ParsedHunk parseHunk(String[] lines, int start) {
        Matcher m = HUNK_HEADER.matcher(lines[start]);
        if (!m.matches()) {
            throw new PatchException("malformed hunk header: " + lines[start]);
        }
        int oldStart = Integer.parseInt(m.group(1));
        int oldCount = m.group(2) == null ? 1 : Integer.parseInt(m.group(2));
        int newStart = Integer.parseInt(m.group(3));
        int newCount = m.group(4) == null ? 1 : Integer.parseInt(m.group(4));
        List<HunkLine> body = new ArrayList<>();
        int oldRemaining = oldCount;
        int newRemaining = newCount;
        boolean oldNoNewline = false;
        boolean newNoNewline = false;
        char lastOp = 0;
        int i = start + 1;
        while (i < lines.length && (oldRemaining > 0 || newRemaining > 0 || lines[i].startsWith("\\"))) {
            String line = lines[i];
            if (line.startsWith("\\")) {
                if (lastOp == '-' || lastOp == ' ') oldNoNewline = true;
                if (lastOp == '+' || lastOp == ' ') newNoNewline = true;
                i++;
                continue;
            }
            char op = line.isEmpty() ? ' ' : line.charAt(0);
            if (op != ' ' && op != '-' && op != '+') {
                throw new PatchException("unexpected line inside hunk at " + (i + 1) + ": " + line);
            }
            String text = line.isEmpty() ? "" : line.substring(1);
            if (op == ' ' || op == '-') {
                if (oldRemaining <= 0) throw new PatchException("hunk has more old lines than its header declares");
                oldRemaining--;
            }
            if (op == ' ' || op == '+') {
                if (newRemaining <= 0) throw new PatchException("hunk has more new lines than its header declares");
                newRemaining--;
            }
            body.add(new HunkLine(op, text));
            lastOp = op;
            i++;
        }
        if (oldRemaining != 0 || newRemaining != 0) {
            throw new PatchException("hunk ended before its declared line counts were satisfied");
        }
        return new ParsedHunk(new Hunk(oldStart, oldCount, newStart, newCount, body, oldNoNewline, newNoNewline), i);
    }

    private static String parseHeader(String raw) {
        String s = raw == null ? "" : raw;
        int tab = s.indexOf('\t');
        if (tab >= 0) s = s.substring(0, tab);
        s = s.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static String normalizeHeaderPath(String path, boolean oldSide) {
        String p = path == null ? "" : path.trim();
        if (oldSide && p.startsWith("a/")) return p.substring(2);
        if (!oldSide && p.startsWith("b/")) return p.substring(2);
        return p;
    }

    private record SplitText(List<String> lines, boolean trailingNewline) {
    }

    private record HunkLine(char op, String text) {
    }

    private record Hunk(int oldStart, int oldCount, int newStart, int newCount,
                        List<HunkLine> lines, boolean oldNoNewline, boolean newNoNewline) {
    }

    private record ParsedHunk(Hunk hunk, int next) {
    }

    private record FilePatch(String oldPath, String newPath, List<Hunk> hunks) {
    }

    private record Change(NPath path, String displayPath, String action, boolean delete,
                          String content, int hunks) {
    }

    private static final class PatchException extends RuntimeException {
        PatchException(String message) {
            super(message);
        }
    }
}
