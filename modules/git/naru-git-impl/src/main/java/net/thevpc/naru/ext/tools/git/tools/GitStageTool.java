package net.thevpc.naru.ext.tools.git.tools;

import net.thevpc.naru.api.model.NaruToolDefinition;
import net.thevpc.naru.api.model.NaruToolDefinitionFunction;
import net.thevpc.naru.api.registry.DefaultNaruTool;
import net.thevpc.naru.api.registry.NaruToolCallContext;
import net.thevpc.naru.api.registry.NaruToolParameter;
import net.thevpc.naru.api.registry.NaruToolTags;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.ext.tools.git.GitHelper;
import net.thevpc.nuts.text.NText;
import net.thevpc.nuts.util.NBlankable;
import org.eclipse.jgit.api.AddCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.Status;

public class GitStageTool extends DefaultNaruTool {

    public GitStageTool() {
        super("git_stage", new String[]{NaruToolTags.DEV, NaruToolTags.GIT, NaruToolTags.WRITE});
    }

    @Override
    public NText getDescription(NaruTask task) {
        return NText.ofPlain("Stage added, modified or deleted files in the Git index. Accepts a path or file pattern (default '.' for everything).");
    }

    @Override
    public NaruToolDefinition getDefinition(NaruTask task) {
        return new NaruToolDefinitionFunction(name(), getDescription(task),
                NaruToolParameter.string("path", "Path or Git pathspec to stage (default '.')", false).build(),
                NaruToolParameter.bool("update", "Only update already tracked files (equivalent to git add -u)", false).build());
    }

    @Override
    public String execute(NaruToolCallContext context) {
        String pattern = context.stringArg("path").orElse(".");
        if (NBlankable.isBlank(pattern)) pattern = ".";
        boolean update = context.booleanArg("update").orElse(false);
        try (Git git = GitHelper.openGit(context.task())) {
            AddCommand add = git.add().addFilepattern(pattern.trim());
            if (update) add.setUpdate(true);
            add.call();
            // Deletions are not always staged by the normal add path; follow with an update pass
            // for the same pathspec so a deleted tracked file is removed from the index too.
            if (!update) {
                git.add().addFilepattern(pattern.trim()).setUpdate(true).call();
            }
            Status status = git.status().call();
            if (status.isClean()) {
                return "Nothing to stage (working tree is clean).";
            }
            StringBuilder sb = new StringBuilder("Staged ").append(pattern.trim()).append(".\n");
            if (!status.getAdded().isEmpty()) sb.append("Added: ").append(String.join(", ", status.getAdded())).append('\n');
            if (!status.getChanged().isEmpty()) sb.append("Changed: ").append(String.join(", ", status.getChanged())).append('\n');
            if (!status.getRemoved().isEmpty()) sb.append("Removed: ").append(String.join(", ", status.getRemoved())).append('\n');
            if (!status.getUncommittedChanges().isEmpty()) {
                sb.append("Still uncommitted: ").append(String.join(", ", status.getUncommittedChanges()));
            } else {
                sb.append("Index now contains all working-tree changes.");
            }
            return sb.toString().stripTrailing();
        } catch (Exception e) {
            return "ERROR running git_stage: " + e.getMessage();
        }
    }
}
