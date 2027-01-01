package net.thevpc.naru.ext.tools.sh;

import net.thevpc.naru.api.access.NaruAccessDecision;
import net.thevpc.naru.api.access.NaruAccessGuard;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruResource;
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

import java.nio.file.Path;
import java.util.List;

/** Background shell job tools: start, inspect, read output, and kill. */
public final class ShellJobTools {
    private ShellJobTools() {
    }

    private static Path workingDir(NaruTask task, String workDir) throws Exception {
        NPath p = !NBlankable.isBlank(workDir) ? task.resolve(workDir) : task.sessionDir();
        return p != null ? p.toFile().get().toPath() : Path.of(".");
    }

    private static int waitSeconds(NaruToolCallContext context) {
        int seconds = context.intArg("wait_seconds").orElse(0);
        if (seconds < 0) return 0;
        return Math.min(seconds, 600);
    }

    private static String describe(ShellJobs.Job job) {
        StringBuilder b = new StringBuilder();
        b.append("job: ").append(job.id).append('\n');
        b.append("status: ").append(job.status()).append('\n');
        b.append("pid: ").append(job.pid()).append('\n');
        b.append("exit_code: ").append(job.exitCode == null ? "-" : job.exitCode).append('\n');
        b.append("command: ").append(job.command).append('\n');
        b.append("working_dir: ").append(job.workingDir).append('\n');
        b.append("started_at: ").append(job.startedAt).append('\n');
        if (job.finishedAt != null) b.append("finished_at: ").append(job.finishedAt).append('\n');
        b.append("output_bytes: ").append(job.outputBytes());
        return b.toString();
    }

    private static String summary(ShellJobs.Job job) {
        return "- " + job.id + " [" + job.status() + "]"
                + " exit=" + (job.exitCode == null ? "-" : job.exitCode)
                + " pid=" + job.pid()
                + " cmd=" + job.command;
    }

    public static final class StartTool extends DefaultNaruTool {
        public StartTool() {
            super("shell_start", new String[]{NaruToolTags.NETWORK, NaruToolTags.EXECUTE, NaruToolTags.WRITE});
        }

        @Override
        public NText getDescription(NaruTask task) {
            return NText.ofPlain("Start a shell command in the background. Returns a job_id for shell_status, shell_output, and shell_kill.");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("command", "Shell command to run in the background", true).build(),
                    NaruToolParameter.string("working_dir", "Directory to run in (defaults to the session directory)", false).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            String command = context.stringArg("command").orNull();
            if (NBlankable.isBlank(command)) return "ERROR: 'command' is required.";
            String workDir = context.stringArg("working_dir").orNull();
            if (NBlankable.isBlank(workDir)) workDir = context.stringArg("workdir").orNull();
            NaruResource shell = NaruResource.shell(command);
            NaruAccessDecision access = NaruAccessGuard.check(context.task(), shell, NaruAction.EXECUTE);
            if (!access.allowed()) {
                return NaruAccessGuard.denyMessage(context.task(), shell, NaruAction.EXECUTE, access);
            }
            try {
                Path cwd = workingDir(context.task(), workDir);
                ShellJobs.Job job = ShellJobs.start(context.task().session(), command, cwd);
                return "Started shell job " + job.id + " (pid " + job.pid() + ")\n"
                        + "working_dir: " + cwd + "\n"
                        + "Use shell_output, shell_status, or shell_kill with job_id \"" + job.id + "\".";
            } catch (Exception e) {
                return "ERROR starting background shell job: " + e.getMessage();
            }
        }
    }

    public static final class OutputTool extends DefaultNaruTool {
        public OutputTool() {
            super("shell_output", new String[]{NaruToolTags.EXECUTE});
        }

        @Override
        public NText getDescription(NaruTask task) {
            return NText.ofPlain("Return the bounded tail of a background shell job's merged stdout/stderr, optionally waiting for it to finish.");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("job_id", "Job id returned by shell_start", true).build(),
                    NaruToolParameter.integer("max_chars", "Maximum characters of output tail (default 8000, max 51200)", false).build(),
                    NaruToolParameter.integer("wait_seconds", "Wait up to this many seconds for the job to finish before reading", false).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            String id = context.stringArg("job_id").orNull();
            if (NBlankable.isBlank(id)) return "ERROR: 'job_id' is required.";
            ShellJobs.Job job = ShellJobs.get(context.task().session(), id.trim());
            if (job == null) return "ERROR: unknown shell job '" + id.trim() + "' in this session.";
            job.await(waitSeconds(context) * 1000L);
            int max = context.intArg("max_chars").orElse(ShellJobs.DEFAULT_OUTPUT_CHARS);
            max = Math.max(1, Math.min(ShellJobs.MAX_OUTPUT_CHARS, max));
            String output = job.outputTail(max);
            String header = "status: " + job.status()
                    + " exit_code: " + (job.exitCode == null ? "-" : job.exitCode) + "\n";
            if (output.isEmpty()) {
                return header + (job.running() ? "(no output yet)" : "(no output)");
            }
            return header + "\n" + output;
        }
    }

    public static final class StatusTool extends DefaultNaruTool {
        public StatusTool() {
            super("shell_status", new String[]{NaruToolTags.EXECUTE});
        }

        @Override
        public NText getDescription(NaruTask task) {
            return NText.ofPlain("List background shell jobs for this session, or report one job's status (optionally waiting for it to finish).");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("job_id", "Optional job id; omit to list all session jobs", false).build(),
                    NaruToolParameter.integer("wait_seconds", "Wait up to this many seconds for the selected job to finish", false).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            String id = context.stringArg("job_id").orNull();
            if (NBlankable.isBlank(id)) {
                List<ShellJobs.Job> jobs = ShellJobs.list(context.task().session());
                if (jobs.isEmpty()) return "No background shell jobs in this session.";
                StringBuilder b = new StringBuilder();
                for (ShellJobs.Job job : jobs) {
                    if (b.length() > 0) b.append('\n');
                    b.append(summary(job));
                }
                return b.toString();
            }
            ShellJobs.Job job = ShellJobs.get(context.task().session(), id.trim());
            if (job == null) return "ERROR: unknown shell job '" + id.trim() + "' in this session.";
            job.await(waitSeconds(context) * 1000L);
            return describe(job);
        }
    }

    public static final class KillTool extends DefaultNaruTool {
        public KillTool() {
            super("shell_kill", new String[]{NaruToolTags.EXECUTE, NaruToolTags.WRITE});
        }

        @Override
        public NText getDescription(NaruTask task) {
            return NText.ofPlain("Stop a background shell job and its child processes.");
        }

        @Override
        public NaruToolDefinition getDefinition(NaruTask task) {
            return new NaruToolDefinitionFunction(name(), getDescription(task),
                    NaruToolParameter.string("job_id", "Job id returned by shell_start", true).build());
        }

        @Override
        public String execute(NaruToolCallContext context) {
            String id = context.stringArg("job_id").orNull();
            if (NBlankable.isBlank(id)) return "ERROR: 'job_id' is required.";
            ShellJobs.Job job = ShellJobs.get(context.task().session(), id.trim());
            if (job == null) return "ERROR: unknown shell job '" + id.trim() + "' in this session.";
            if (!job.kill()) {
                return "Shell job " + job.id + " is not running (status=" + job.status()
                        + ", exit_code=" + (job.exitCode == null ? "-" : job.exitCode) + ").";
            }
            return "Killed shell job " + job.id + " (status=" + job.status()
                    + ", exit_code=" + (job.exitCode == null ? "-" : job.exitCode) + ").";
        }
    }
}
