package net.thevpc.naru.ext.budget;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruSessionListener;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.model.NaruModelKey;
import net.thevpc.naru.api.registry.NaruDirective;
import net.thevpc.naru.api.routine.NaruStmtResult;
import net.thevpc.naru.api.scheduler.NaruEvent;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.impl.engine.NaruSessionImpl;
import net.thevpc.naru.impl.registry.NaruDirectiveCallContextImpl;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.time.NDuration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class NaruBudgetCapsTest {
    private static final NaruModelKey MODEL = new NaruModelKey("test", "m");

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    private static NaruSessionImpl newSession(NPath dir, List<NaruEvent> events) {
        NaruWorkspace agent = NaruWorkspace.of();
        agent.projectDirectory(dir);
        return (NaruSessionImpl) agent.newSession()
                .sessionDir(dir)
                .interaction(null)
                .configureDefaults(true)
                .sessionListener(new NaruSessionListener() {
                    @Override
                    public void onEventAppended(NaruEvent e) {
                        if (events != null) events.add(e);
                    }

                    @Override
                    public void sessionStarted(NaruSession s) {
                    }

                    @Override
                    public void sessionStopped(NaruSession s) {
                    }

                    @Override
                    public void onSessionReloaded(NaruSession s) {
                    }
                })
                .directiveFilter(null)
                .toolFilter(null)
                .tagFilter(null)
                .build();
    }

    private static void call(NaruSessionImpl session, NaruTask task, long prompt, long completion) {
        session.reportModelCallUsage(task, MODEL, prompt, completion, -1, -1, Map.of(), NDuration.ofMillis(1));
    }

    @Test
    public void capsPersistInTheProjectAndUnsetRemovesThem() {
        NPath dir = NPath.ofTempFolder("naru-budget-caps-persist-" + System.nanoTime());
        NaruSessionImpl s1 = newSession(dir, null);
        NaruBudgetService svc1 = NaruBudgetExtension.budget(s1);
        svc1.setCap(new NaruBudgetCap("daily", 1000, 75, Map.of("session", s1.uuid())));
        assertTrue(dir.resolve(".naru/config/budget-caps.tson").isRegularFile());

        NaruSessionImpl s2 = newSession(dir, null);
        NaruBudgetService svc2 = NaruBudgetExtension.budget(s2);
        NaruBudgetCap loaded = svc2.caps().get("daily");
        assertNotNull(loaded);
        assertEquals(1000, loaded.maxTokens());
        assertEquals(75, loaded.warnPercent());
        assertEquals(s1.uuid(), loaded.labels().get("session"));

        svc2.unsetCap("daily");
        NaruSessionImpl s3 = newSession(dir, null);
        assertTrue(NaruBudgetExtension.budget(s3).caps().isEmpty());
    }

    @Test
    public void capWarnsAtThresholdBlocksAtLimitAndPersistsHistory() {
        NPath dir = NPath.ofTempFolder("naru-budget-caps-enforce-" + System.nanoTime());
        List<NaruEvent> events = new ArrayList<>();
        NaruSessionImpl s = newSession(dir, events);
        NaruBudgetService svc = NaruBudgetExtension.budget(s);
        svc.setCap(new NaruBudgetCap("sess", 100, 80, Map.of("session", s.uuid())));
        NaruBudgetExtension ext = s.registry()
                .extension(NaruBudgetExtension.NAME, NaruBudgetExtension.class).get();
        NaruTask task = s.newTask(NaruTaskSpec.of());

        assertNull(ext.refuseModelRequest(task));
        call(s, task, 70, 10); // 80 -> warning threshold
        List<NaruBudgetCapStatus> statuses = svc.capStatuses(task);
        assertEquals(1, statuses.size());
        assertEquals(80, statuses.get(0).usedTokens());
        assertTrue(statuses.get(0).warning());
        assertFalse(statuses.get(0).exceeded());
        assertTrue(events.stream().anyMatch(e -> "budget-cap-alert".equals(e.name())
                && e.payload("level") != null
                && "warning".equals(e.payload("level").asStringValue().orNull())), events.toString());
        assertTrue(task.history().stream().anyMatch(m -> m.getFilteredContent() != null
                && m.getFilteredContent().contains("budget cap 'sess' warning")));
        assertNull(ext.refuseModelRequest(task));

        call(s, task, 10, 10); // 100 -> exceeded
        String refusal = ext.refuseModelRequest(task);
        assertNotNull(refusal);
        assertTrue(refusal.contains("cap 'sess'") && refusal.contains("100 / 100"), refusal);
        long exceededAlerts = events.stream().filter(e -> "budget-cap-alert".equals(e.name())
                && e.payload("level") != null
                && "exceeded".equals(e.payload("level").asStringValue().orNull())).count();
        assertEquals(1, exceededAlerts);

        call(s, task, 5, 0); // still exceeded: no duplicate alert
        assertEquals(1, events.stream().filter(e -> "budget-cap-alert".equals(e.name())
                && e.payload("level") != null
                && "exceeded".equals(e.payload("level").asStringValue().orNull())).count());
    }

    @Test
    public void sessionCapDoesNotCountOrBlockAnotherSession() {
        NPath dir = NPath.ofTempFolder("naru-budget-caps-scope-" + System.nanoTime());
        NaruSessionImpl s1 = newSession(dir, null);
        NaruBudgetService svc1 = NaruBudgetExtension.budget(s1);
        svc1.setCap(new NaruBudgetCap("only-s1", 100, 80, Map.of("session", s1.uuid())));
        call(s1, null, 150, 0);
        assertNotNull(s1.registry().extension(NaruBudgetExtension.NAME, NaruBudgetExtension.class)
                .get().refuseModelRequest(null));

        NaruSessionImpl s2 = newSession(dir, null);
        NaruBudgetService svc2 = NaruBudgetExtension.budget(s2);
        assertTrue(svc2.capStatuses(null).isEmpty(), "the cap does not apply to another session");
        assertNull(s2.registry().extension(NaruBudgetExtension.NAME, NaruBudgetExtension.class)
                .get().refuseModelRequest(null));
        call(s2, null, 500, 0);
        // still unblocked: s2's tokens do not count toward s1's cap
        assertNull(s2.registry().extension(NaruBudgetExtension.NAME, NaruBudgetExtension.class)
                .get().refuseModelRequest(null));
    }

    @Test
    public void directiveSetsListsAndUnsetsCaps() {
        NPath dir = NPath.ofTempFolder("naru-budget-caps-directive-" + System.nanoTime());
        NaruSessionImpl s = newSession(dir, null);
        NaruTask task = s.newTask(NaruTaskSpec.of());
        NaruBudgetDirective directive = new NaruBudgetDirective();
        NaruBudgetService svc = NaruBudgetExtension.budget(s);

        NaruStmtResult set = task.invokeDirective(directive,
                new NaruDirectiveCallContextImpl("budget",
                        "cap set project-cap --max-tokens=500 --warn-percent=70 --scope=project", task));
        assertEquals(0, set.exitCode());
        assertEquals(500, svc.caps().get("project-cap").maxTokens());
        assertEquals(70, svc.caps().get("project-cap").warnPercent());
        assertTrue(svc.caps().get("project-cap").labels().isEmpty());

        NaruStmtResult list = task.invokeDirective(directive,
                new NaruDirectiveCallContextImpl("budget", "cap list", task));
        assertEquals(0, list.exitCode());
        assertTrue(list.successValue().asStringValue().orElse("").contains("project-cap"));

        NaruStmtResult unset = task.invokeDirective(directive,
                new NaruDirectiveCallContextImpl("budget", "cap unset project-cap", task));
        assertEquals(0, unset.exitCode());
        assertFalse(svc.caps().containsKey("project-cap"));
    }
}
