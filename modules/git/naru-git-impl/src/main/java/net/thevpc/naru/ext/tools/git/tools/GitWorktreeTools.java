package net.thevpc.naru.ext.tools.git.tools;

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
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.text.NText;
import net.thevpc.nuts.util.NBlankable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Git worktree add/list/remove tools for isolated parallel work. */
public final class GitWorktreeTools {
    private GitWorktreeTools() {
    }

    private static String run(Path repo, int timeoutSeconds, String... args) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.add("-C");
        cmd.add(repo.toString());
        for (String a : args) cmd.add(a);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!p.waitFor(Math.max(1, timeoutSeconds), TimeUnit.SECONDS)) {
            p.destroyForcibly();
            return "ERROR: git command timed out";
        }
        if (p.exitValue() != 0) return "ERROR: " + out.strip();
        return out.strip();
    }

    private static Path repo(NaruTask task) throws Exception {
        return task.workingDir().toFile().get().toPath();
    }

    public static final class AddTool extends DefaultNaruTool {
        public AddTool() {
            super("git_worktree_add", new String[]{NaruToolTags.GIT, NaruToolTags.DEV, NaruToolTags.WRITE});
        }

        @Override
        public NText getDescription(NaruTask task) {
            return NText.ofPlain("Create an isolated git worktree on a new branch (default branch naru/<name>-<id>). Returns its path.");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("name", "Optional short name for the branch/worktree", false).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            try {
                Path repo = repo(context.task());
                String base = context.stringArg("name").orElse("task").trim().toLowerCase(Locale.ROOT)
                        .replaceAll("[^a-z0-9._-]+", "-");
                if (base.isBlank()) base = "task";
                String suffix = Long.toHexString(System.nanoTime());
                String branch = "naru/" + base + "-" + suffix;
                Path target = repo.resolve(".naru").resolve("local").resolve("worktrees").resolve(base + "-" + suffix);
                NaruResource shell = NaruResource.shell("git worktree add " + target + " " + branch);
                NaruAccessDecision shellAccess = NaruAccessGuard.check(context.task(), shell, NaruAction.EXECUTE);
                if (!shellAccess.allowed()) return NaruAccessGuard.denyMessage(context.task(), shell, NaruAction.EXECUTE, shellAccess);
                NaruResource file = NaruResource.of(NaruResourceType.DIR, target.toString());
                NaruAccessDecision writeAccess = NaruAccessGuard.check(context.task(), file, NaruAction.WRITE);
                if (!writeAccess.allowed()) return NaruAccessGuard.denyMessage(context.task(), file, NaruAction.WRITE, writeAccess);
                Files.createDirectories(target.getParent());
                String out = run(repo, 60, "worktree", "add", "-q", "-b", branch, target.toString(), "HEAD");
                if (out.startsWith("ERROR:")) return out;
                return "Created worktree\n  path: " + target + "\n  branch: " + branch;
            } catch (Exception e) {
                return "ERROR running git_worktree_add: " + e.getMessage();
            }
        }
    }

    public static final class ListTool extends DefaultNaruTool {
        public ListTool() {
            super("git_worktree_list", new String[]{NaruToolTags.GIT, NaruToolTags.DEV});
        }

        @Override
        public NText getDescription(NaruTask task) {
            return NText.ofPlain("List the repository's git worktrees (path, HEAD, branch).");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task));
        }

        @Override
        public String execute(NaruToolCallContext context) {
            try {
                String out = run(repo(context.task()), 30, "worktree", "list", "--porcelain");
                if (out.startsWith("ERROR:")) return out;
                StringBuilder sb = new StringBuilder();
                for (String line : out.split("\n")) {
                    if (line.startsWith("worktree ")) sb.append("- ").append(line.substring(9));
                    else if (line.startsWith("branch ")) sb.append("  branch: ").append(line.substring(7).replace("refs/heads/", ""));
                    else if (line.equals("detached")) sb.append("  (detached)");
                    if (line.isEmpty() && sb.length() > 0) sb.append('\n');
                }
                return sb.length() == 0 ? "No git worktrees." : sb.toString().stripTrailing();
            } catch (Exception e) {
                return "ERROR running git_worktree_list: " + e.getMessage();
            }
        }
    }

    public static final class RemoveTool extends DefaultNaruTool {
        public RemoveTool() {
            super("git_worktree_remove", new String[]{NaruToolTags.GIT, NaruToolTags.DEV, NaruToolTags.WRITE});
        }

        @Override
        public NText getDescription(NaruTask task) {
            return NText.ofPlain("Remove a linked git worktree by path (optionally force when it has uncommitted changes).");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("path", "Worktree path to remove", true).build(),
                    NaruToolParameter.bool("force", "Force removal of a dirty worktree", false).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            try {
                String pathArg = context.stringArg("path").orNull();
                if (NBlankable.isBlank(pathArg)) return "ERROR: path is required";
                Path target = context.task().resolve(pathArg.trim()).toFile().get().toPath();
                NaruResource dir = NaruResource.of(NaruResourceType.DIR, target.toString());
                NaruAccessDecision access = NaruAccessGuard.check(context.task(), dir, NaruAction.WRITE);
                if (!access.allowed()) return NaruAccessGuard.denyMessage(context.task(), dir, NaruAction.WRITE, access);
                List<String> args = new ArrayList<>();
                args.add("worktree"); args.add("remove");
                if (context.booleanArg("force").orElse(false)) args.add("--force");
                args.add(target.toString());
                String out = run(repo(context.task()), 60, args.toArray(new String[0]));
                return out.startsWith("ERROR:") ? out : "Removed worktree " + target;
            } catch (Exception e) {
                return "ERROR running git_worktree_remove: " + e.getMessage();
            }
        }
    }
}
