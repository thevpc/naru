package net.thevpc.naru.ext.tools.tasks;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertTrue;

public class NaruSleepDirectiveTest {

    private NaruSession session;

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.stop();
        }
    }

    private NaruSession newSession() {
        NPath dir = NPath.ofTempFolder("naru-sleep-" + System.nanoTime());
        NaruWorkspace workspace = NaruWorkspace.of();
        workspace.projectDirectory(dir);
        session = workspace.newSession()
                .sessionDir(dir)
                .interaction(new NaruStreamInteraction(o -> {
                }))
                .build();
        session.start();
        return session;
    }

    @Test
    @Timeout(20)
    void sleepYieldsTheSchedulerWorkerAndResumesAfterTheDelay() {
        NaruSession s = newSession();
        long started = System.nanoTime();

        NaruTask sleeping = s.run(NaruTaskSpec.of()
                .statements("/sleep 250ms", "/print after-sleep"));
        assertTrue(await(() -> sleeping.status() == net.thevpc.naru.api.scheduler.NaruTaskStatus.BLOCKED_ON_EVENT, 2000),
                () -> "the sleeping task should park instead of occupying the worker: " + sleeping.status());

        NaruTask other = s.run(NaruTaskSpec.of().statements("/print quick"));
        assertTrue(other.await(Duration.ofSeconds(2)),
                "another task must be able to run while one sleeps");
        assertTrue(other.isSuccess(), () -> "other task failed: " + other.error().orElse(null));
        assertTrue(sleeping.status() == net.thevpc.naru.api.scheduler.NaruTaskStatus.BLOCKED_ON_EVENT,
                "the other task ran before the sleep elapsed");

        assertTrue(sleeping.await(Duration.ofSeconds(5)), "sleeping task should resume and finish");
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
        assertTrue(elapsedMs >= 200, "resumed too early after " + elapsedMs + " ms");
        assertTrue(sleeping.isSuccess(), () -> "sleep task failed: " + sleeping.error().orElse(null));
        assertTrue(sleeping.history().stream()
                        .anyMatch(m -> m.getFilteredContent() != null
                                && m.getFilteredContent().contains("after-sleep")),
                () -> "statements after /sleep did not run: " + sleeping.history());
    }

    private static boolean await(java.util.function.BooleanSupplier condition, long millis) {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return condition.getAsBoolean();
    }
}
