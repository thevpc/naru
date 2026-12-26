package net.thevpc.naru.ext.tools.plan;

import net.thevpc.naru.api.agent.NaruInputRequest;
import net.thevpc.naru.api.agent.NaruInteraction;
import net.thevpc.naru.api.agent.NaruLogMode;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.AbstractNaruModelProvider;
import net.thevpc.naru.api.model.NaruCachingMode;
import net.thevpc.naru.api.model.NaruModelCapabilities;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.model.NaruModelConfig;
import net.thevpc.naru.api.model.NaruModelContext;
import net.thevpc.naru.api.model.NaruModelProtocol;
import net.thevpc.naru.api.model.NaruModelRequest;
import net.thevpc.naru.api.model.NaruResponse;
import net.thevpc.naru.api.plan.NaruPlanService;
import net.thevpc.naru.api.scheduler.NaruTaskMode;
import net.thevpc.naru.api.scheduler.NaruTaskStatus;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.util.NOptional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end execution of an activated plan: dispatch, dependency ordering,
 * retries, both validator gates and deactivation preemption.
 */
@Timeout(60)
public class NaruPlanExecutionTest {

    private NaruSession session;
    private NaruTask host;

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            try {
                session.stop();
            } catch (Exception ignored) {
            }
            session = null;
        }
    }

    private static final NaruInteraction SILENT = new NaruInteraction() {
        @Override
        public void requestInput(NaruInputRequest request) {
        }

        @Override
        public void write(NaruLogMode mode, NMsg message) {
        }
    };

    /** A minimal model provider that answers with text, or APPROVE for review prompts. */
    static final class StubProvider extends AbstractNaruModelProvider {
        StubProvider() {
            super("stub", new String[0]);
        }

        @Override
        public NOptional<NaruModelProtocol> getProtocol(NaruModelConfig model, NaruModelContext context) {
            return NOptional.of(new NaruModelProtocol() {
                @Override
                public String providerName() {
                    return "stub";
                }

                @Override
                public NaruResponse chat(NaruModelRequest request, NaruModelContext ctx) {
                    String text = "";
                    if (request.messages() != null) {
                        for (NaruMessage m : request.messages()) {
                            if (m.getRole() == net.thevpc.naru.api.agent.NaruRole.user
                                    && m.getFilteredContent() != null) {
                                text = m.getFilteredContent();
                            }
                        }
                    }
                    String answer = text.contains("Review the result")
                            ? "APPROVE looks good"
                            : "executed";
                    NaruResponse r = new NaruResponse();
                    r.setMessage(NaruMessage.assistant(answer));
                    r.setDone(true);
                    r.setPromptTokens(10);
                    r.setEvalTokens(2);
                    return r;
                }

                @Override
                public NaruModelCapabilities getCapabilities() {
                    return new NaruModelCapabilities() {
                        @Override
                        public long contextLength() {
                            return 10000;
                        }

                        @Override
                        public boolean isVision() {
                            return false;
                        }

                        @Override
                        public boolean isTools() {
                            return true;
                        }

                        @Override
                        public boolean isEmbedding() {
                            return false;
                        }

                        @Override
                        public boolean isTextOnly() {
                            return true;
                        }

                        @Override
                        public NaruCachingMode cachingMode() {
                            return NaruCachingMode.NONE;
                        }

                        @Override
                        public java.util.Set<String> keys() {
                            return java.util.Set.of();
                        }

                        @Override
                        public NElement toElement() {
                            return NElement.ofObjectBuilder().build();
                        }
                    };
                }
            });
        }

        @Override
        public List<String> findModelIds(NaruModelContext context) {
            return List.of("m");
        }
    }

    private void startSession() {
        NPath dir = NPath.ofTempFolder("naru-plan-exec-" + System.nanoTime());
        NaruWorkspace agent = NaruWorkspace.of();
        agent.projectDirectory(dir);
        session = agent.newSession()
                .sessionDir(dir)
                .interaction(SILENT)
                .sessionListener(null)
                .directiveFilter(null)
                .toolFilter(null)
                .tagFilter(null)
                .build();
        session.registry().registerModelProvider(new StubProvider());
        host = session.newTask(NaruTaskSpec.of()
                .name("host")
                .model("stub/m")
                .promptMode(session.registry().mode("implement").orNull()));
        host.taskMode(NaruTaskMode.INTERACTIVE);
        host.fg();
        session.start();
        host.unhold();
        assertTrue(await(() -> host.status() == NaruTaskStatus.BLOCKED_ON_INPUT, 3000),
                "host task should park on input");
    }

    private static boolean await(BooleanSupplier condition, long millis) {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            try {
                Thread.sleep(15);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return condition.getAsBoolean();
    }

    private NaruPlanManager manager() {
        return NaruPlanExtension.plans(session);
    }

    @Test
    void activatedPlanDispatchesDependenciesInOrder() {
        startSession();
        NaruPlan plan = manager().createPlan("ship the feature", List.of(
                NaruPlanItemSpec.of("a", "/print root-done"),
                NaruPlanItemSpec.of("b", "/print child-done").dependsOn("a")
        ));
        NaruPlanService.of(session).activate(plan.id());

        assertTrue(await(() -> plan.status() == NaruPlanStatus.COMPLETED, 10000),
                () -> "plan did not complete: " + plan.render());
        for (NaruPlanItem item : plan.items()) {
            assertEquals(NaruPlanItemStatus.DONE, item.status(), item.description());
            assertEquals(1, item.attempts(), "each item runs once: " + item.description());
        }
    }

    @Test
    void failedAttemptRetriesUpToTheLimit() {
        startSession();
        session.setSessionEnv("plan.maxAttempts", NElement.of(3));
        NaruPlan plan = manager().createPlan("retry once", List.of(
                NaruPlanItemSpec.of("a", "/assert planAttempt >= 2")
        ));
        NaruPlanService.of(session).activate(plan.id());

        assertTrue(await(() -> plan.status() == NaruPlanStatus.COMPLETED, 10000),
                () -> "retry did not complete: " + plan.render());
        assertEquals(NaruPlanItemStatus.DONE, plan.items().get(0).status());
        assertEquals(2, plan.items().get(0).attempts(),
                "first attempt fails, second succeeds");
    }

    @Test
    void exhaustedAttemptsMarkTheItemFailed() {
        startSession();
        session.setSessionEnv("plan.maxAttempts", NElement.of(2));
        NaruPlan plan = manager().createPlan("never passes", List.of(
                NaruPlanItemSpec.of("a", "/assert 1 == 2")
        ));
        NaruPlanService.of(session).activate(plan.id());

        assertTrue(await(() -> plan.items().get(0).status() == NaruPlanItemStatus.FAILED, 10000),
                () -> "item did not fail: " + plan.render());
        assertEquals(2, plan.items().get(0).attempts());
        assertNotNull(plan.items().get(0).notes());
        assertTrue(plan.items().get(0).notes().contains("max attempts"), plan.items().get(0).notes());
    }

    @Test
    void modelReviewValidatorRunsASeparateReviewTask() {
        startSession();
        NaruPlan plan = manager().createPlan("reviewed", List.of(
                NaruPlanItemSpec.of("a", "/print work-done")
                        .validator(NaruPlanValidatorKind.MODEL_REVIEW)
        ));
        NaruPlanService.of(session).activate(plan.id());

        assertTrue(await(() -> plan.status() == NaruPlanStatus.COMPLETED, 10000),
                () -> "reviewed item did not complete: " + plan.render());
        NaruPlanItem item = plan.items().get(0);
        assertEquals(NaruPlanItemStatus.DONE, item.status());
        assertTrue(item.notes() != null && item.notes().startsWith("approved:"), item.notes());
    }

    @Test
    void userApprovalValidatorWaitsForHumanInput() {
        startSession();
        NaruPlan plan = manager().createPlan("approved release", List.of(
                NaruPlanItemSpec.of("a", "/print release-done")
                        .validator(NaruPlanValidatorKind.USER_APPROVAL)
        ));
        NaruPlanService.of(session).activate(plan.id());

        NaruPlanItem item = plan.items().get(0);
        assertTrue(await(() -> item.status() == NaruPlanItemStatus.VALIDATING
                && item.taskId() != null
                && session.pendingInputs().stream().anyMatch(p -> p.taskId() == item.taskId()), 10000),
                () -> "approval task should wait on input: " + plan.render());
        String requestId = session.pendingInputs().stream()
                .filter(p -> p.taskId() == item.taskId()).findFirst().get().requestId();
        assertTrue(session.deliverPendingInput(requestId, "yes"));

        assertTrue(await(() -> plan.status() == NaruPlanStatus.COMPLETED, 10000),
                () -> "approved item did not complete: " + plan.render());
        assertTrue(item.notes() != null && item.notes().contains("approved by user"), item.notes());
    }

    @Test
    void deactivateCancelsRunningTaskAndReturnsItemToReady() {
        startSession();
        NaruPlan plan = manager().createPlan("pause me", List.of(
                NaruPlanItemSpec.of("a", "/input --var=x waiting")
        ));
        NaruPlanService.of(session).activate(plan.id());
        NaruPlanItem item = plan.items().get(0);
        assertTrue(await(() -> item.status() == NaruPlanItemStatus.RUNNING
                && item.taskId() != null
                && session.pendingInputs().stream().anyMatch(p -> p.taskId() == item.taskId()), 10000),
                () -> "running item should park on its /input statement: " + plan.render());

        NaruPlanService.of(session).deactivate();

        assertTrue(await(() -> item.status() == NaruPlanItemStatus.READY, 5000),
                () -> "cancelled item should be ready again: " + plan.render());
        assertTrue(item.notes() != null && item.notes().contains("interrupted"), item.notes());
        assertEquals(0, item.attempts(), "preemption must not burn an attempt");
        assertTrue(session.findTask(item.taskId() == null ? -1 : item.taskId()).isEmpty());
    }

    @Test
    void parallelIndependentItemsRespectMaxConcurrency() {
        startSession();
        session.setSessionEnv("plan.maxConcurrency", NElement.of(2));
        NaruPlan plan = manager().createPlan("parallel", List.of(
                NaruPlanItemSpec.of("a", "/input --var=x one"),
                NaruPlanItemSpec.of("b", "/input --var=x two")
        ));
        NaruPlanService.of(session).activate(plan.id());

        assertTrue(await(() -> plan.items().stream()
                        .allMatch(i -> i.status() == NaruPlanItemStatus.RUNNING
                                && i.taskId() != null
                                && session.pendingInputs().stream()
                                        .anyMatch(p -> p.taskId() == i.taskId())),
                10000), () -> "both independent items should start and park on input: " + plan.render());
        List<NaruPlanItem> items = plan.items();
        for (NaruPlanItem i : items) {
            String req = session.pendingInputs().stream()
                    .filter(p -> p.taskId() == i.taskId()).findFirst().orElseThrow().requestId();
            session.deliverPendingInput(req, "ok");
        }
        assertTrue(await(() -> plan.status() == NaruPlanStatus.COMPLETED, 10000),
                () -> String.valueOf(plan.render()));
    }
}
