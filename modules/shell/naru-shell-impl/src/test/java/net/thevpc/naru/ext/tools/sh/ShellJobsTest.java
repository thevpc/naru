package net.thevpc.naru.ext.tools.sh;

import net.thevpc.naru.api.access.NaruAccessEffect;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruPermissionRule;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.registry.NaruToolCallContextImpl;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShellJobsTest {

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    private static NaruSession session() {
        NPath dir = NPath.ofTempFolder("naru-shell-jobs-" + System.nanoTime());
        NaruWorkspace ws = NaruWorkspace.of();
        ws.projectDirectory(dir);
        return ws.newSession()
                .sessionDir(dir)
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(true)
                .build();
    }

    private static String call(NaruTask task, net.thevpc.naru.api.registry.NaruTool tool, Map<String, NElement> args) {
        return tool.execute(new NaruToolCallContextImpl(args, task));
    }

    private static String start(NaruTask task, String command) {
        return call(task, new ShellJobTools.StartTool(), Map.of("command", NElement.of(command)));
    }

    private static String jobId(String started) {
        Matcher m = Pattern.compile("shell job (job-\\d+)").matcher(started);
        assertTrue(m.find(), started);
        return m.group(1);
    }

    private static long pid(String started) {
        Matcher m = Pattern.compile("pid (\\d+)").matcher(started);
        assertTrue(m.find(), started);
        return Long.parseLong(m.group(1));
    }

    @Test
    void startOutputWaitStatusAndListWork() throws Exception {
        NaruSession s = session();
        NaruTask task = s.newTask(NaruTaskSpec.of());
        try {
            assertTrue(s.registry().sessionExtensions().stream().anyMatch(e -> "shell-jobs".equals(e.name())),
                    "shell-jobs extension is service-discovered");
            String started = start(task, "echo hello; sleep 0.2; echo bye");
            assertTrue(started.contains("Started shell job"), started);
            String id = jobId(started);

            String output = call(task, new ShellJobTools.OutputTool(), Map.of(
                    "job_id", NElement.of(id), "wait_seconds", NElement.of(5), "max_chars", NElement.of(1000)));
            assertTrue(output.contains("status: exited"), output);
            assertTrue(output.contains("exit_code: 0"), output);
            assertTrue(output.contains("hello"), output);
            assertTrue(output.contains("bye"), output);

            String status = call(task, new ShellJobTools.StatusTool(), Map.of("job_id", NElement.of(id)));
            assertTrue(status.contains("job: " + id), status);
            assertTrue(status.contains("status: exited"), status);
            assertTrue(status.contains("command: echo hello"), status);

            String list = call(task, new ShellJobTools.StatusTool(), Map.of());
            assertTrue(list.contains("- " + id + " [exited]"), list);
        } finally {
            ShellJobs.closeSession(s);
        }
    }

    @Test
    void runningJobCanBeKilledWithItsProcessTree() throws Exception {
        NaruSession s = session();
        NaruTask task = s.newTask(NaruTaskSpec.of());
        try {
            String started = start(task, "sleep 30");
            String id = jobId(started);
            long pid = pid(started);
            String before = call(task, new ShellJobTools.StatusTool(), Map.of("job_id", NElement.of(id)));
            assertTrue(before.contains("status: running"), before);

            String killed = call(task, new ShellJobTools.KillTool(), Map.of("job_id", NElement.of(id)));
            assertTrue(killed.contains("Killed shell job " + id), killed);
            String after = call(task, new ShellJobTools.StatusTool(), Map.of("job_id", NElement.of(id)));
            assertTrue(after.contains("status: killed"), after);
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false) && System.nanoTime() < until) {
                Thread.sleep(25);
            }
            assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false), "process tree killed");

            String secondKill = call(task, new ShellJobTools.KillTool(), Map.of("job_id", NElement.of(id)));
            assertTrue(secondKill.contains("is not running"), secondKill);
        } finally {
            ShellJobs.closeSession(s);
        }
    }

    @Test
    void permissionDenialPreventsStartingAJob() throws Exception {
        NaruSession s = session();
        NaruTask task = s.newTask(NaruTaskSpec.of());
        try {
            s.accessPolicy().putRule(new NaruPermissionRule()
                    .id("deny-shell-start")
                    .resourceType(NaruResourceType.SHELL)
                    .patterns("rm **")
                    .actions(NaruAction.EXECUTE)
                    .effect(NaruAccessEffect.DENY));
            String denied = start(task, "rm -rf /tmp/x");
            assertTrue(denied.startsWith("ERROR: permission denied"), denied);
            assertTrue(ShellJobs.list(s).isEmpty());
        } finally {
            ShellJobs.closeSession(s);
        }
    }

    @Test
    void closingTheSessionExtensionKillsRunningJobs() throws Exception {
        NaruSession s = session();
        NaruTask task = s.newTask(NaruTaskSpec.of());
        ShellSessionExtension extension = new ShellSessionExtension();
        extension.open(s);
        try {
            String started = start(task, "sleep 30");
            long pid = pid(started);
            assertTrue(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
            extension.close();
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false) && System.nanoTime() < until) {
                Thread.sleep(25);
            }
            assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false), "session close killed job");
            assertTrue(ShellJobs.list(s).isEmpty());
        } finally {
            ShellJobs.closeSession(s);
        }
    }

    @Test
    void blockingRunShellHonoursTaskInterrupt() throws Exception {
        NaruSession s = session();
        NaruTask task = s.newTask(NaruTaskSpec.of());
        try {
            AtomicReference<String> result = new AtomicReference<>();
            long started = System.nanoTime();
            Thread worker = Thread.ofVirtual().start(() -> result.set(call(task, new RunShellTool(),
                    Map.of("command", NElement.of("sleep 10"), "timeout_seconds", NElement.of(30)))));
            Thread.sleep(250);
            task.interrupt();
            worker.join(TimeUnit.SECONDS.toMillis(5));
            assertFalse(worker.isAlive(), "run_shell returned after task interrupt");
            assertTrue(result.get() != null && result.get().contains("command cancelled"), String.valueOf(result.get()));
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertTrue(elapsedMs < 5000, "cancellation returned promptly: " + elapsedMs + "ms");
        } finally {
            ShellJobs.closeSession(s);
        }
    }
}
