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
import org.eclipse.jgit.api.CreateBranchCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.ListBranchCommand;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;

/** Local Git branch listing, creation and switching tools. */
public final class GitBranchTools {
    private GitBranchTools() {
    }

    private static String branchName(NaruToolCallContext context) {
        String name = context.stringArg("name").orNull();
        if (NBlankable.isBlank(name)) return null;
        return name.trim();
    }

    public static final class ListTool extends DefaultNaruTool {
        public ListTool() {
            super("git_branch_list", new String[]{NaruToolTags.DEV, NaruToolTags.GIT});
        }

        @Override
        public NText getDescription(NaruTask task) {
            return NText.ofPlain("List local Git branches, marking the current branch with '*'.");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task));
        }

        @Override
        public String execute(NaruToolCallContext context) {
            try (Git git = GitHelper.openGit(context.task())) {
                String current = git.getRepository().getBranch();
                var refs = git.branchList().setListMode(ListBranchCommand.ListMode.ALL).call();
                if (refs == null || refs.isEmpty()) return "No branches found.";
                StringBuilder sb = new StringBuilder();
                for (Ref ref : refs) {
                    String name = Repository.shortenRefName(ref.getName());
                    boolean local = ref.getName().startsWith("refs/heads/");
                    if (!local) continue;
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(name.equals(current) ? "* " : "  ").append(name);
                }
                return sb.length() == 0 ? "No local branches found." : sb.toString();
            } catch (Exception e) {
                return "ERROR running git_branch_list: " + e.getMessage();
            }
        }
    }

    public static final class CreateTool extends DefaultNaruTool {
        public CreateTool() {
            super("git_branch_create", new String[]{NaruToolTags.DEV, NaruToolTags.GIT, NaruToolTags.WRITE});
        }

        @Override
        public NText getDescription(NaruTask task) {
            return NText.ofPlain("Create a local Git branch at HEAD and optionally switch to it (default checkout=true).");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("name", "New branch name", true).build(),
                    NaruToolParameter.bool("checkout", "Switch to the new branch after creating it (default true)", false).build(),
                    NaruToolParameter.bool("force", "Overwrite an existing branch with the same name", false).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            String name = branchName(context);
            if (name == null) return "ERROR: 'name' is required.";
            boolean checkout = context.booleanArg("checkout").orElse(true);
            boolean force = context.booleanArg("force").orElse(false);
            try (Git git = GitHelper.openGit(context.task())) {
                CreateBranchCommand cmd = git.branchCreate().setName(name);
                if (force) cmd.setForce(true);
                cmd.call();
                if (checkout) {
                    git.checkout().setName(name).call();
                }
                return "Created branch " + name + (checkout ? " and switched to it." : ".");
            } catch (Exception e) {
                return "ERROR running git_branch_create: " + e.getMessage();
            }
        }
    }

    public static final class SwitchTool extends DefaultNaruTool {
        public SwitchTool() {
            super("git_branch_switch", new String[]{NaruToolTags.DEV, NaruToolTags.GIT, NaruToolTags.WRITE});
        }

        @Override
        public NText getDescription(NaruTask task) {
            return NText.ofPlain("Switch to an existing local Git branch. Refuses a dirty working tree unless force=true.");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("name", "Local branch name", true).build(),
                    NaruToolParameter.bool("force", "Allow switching with uncommitted changes (default false)", false).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            String name = branchName(context);
            if (name == null) return "ERROR: 'name' is required.";
            boolean force = context.booleanArg("force").orElse(false);
            try (Git git = GitHelper.openGit(context.task())) {
                if (name.equals(git.getRepository().getBranch())) {
                    return "Already on branch " + name + ".";
                }
                if (!force) {
                    Status status = git.status().call();
                    if (!status.isClean()) {
                        return "ERROR: working tree has uncommitted changes; commit, stash, or pass force=true before switching branches.";
                    }
                }
                git.checkout().setName(name).call();
                return "Switched to branch " + name + ".";
            } catch (Exception e) {
                return "ERROR running git_branch_switch: " + e.getMessage();
            }
        }
    }
}
