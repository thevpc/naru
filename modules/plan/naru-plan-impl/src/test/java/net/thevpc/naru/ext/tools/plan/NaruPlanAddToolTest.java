package net.thevpc.naru.ext.tools.plan;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.registry.NaruToolCallContextImpl;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.ext.tools.plan.tools.PlanAddTool;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class NaruPlanAddToolTest {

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

    @Test
    void planAddToolAppendsKeyedItemsWithDependencies() {
        NaruWorkspace dir = NaruWorkspace.of();
        dir.projectDirectory(NPath.ofTempFolder("naru-plan-add-" + System.nanoTime()));
        session = dir.newSession()
                .sessionDir(dir.projectDirectory())
                .interaction(null)
                .sessionListener(null)
                .directiveFilter(null)
                .toolFilter(null)
                .tagFilter(null)
                .build();
        NaruTask task = session.newTask(NaruTaskSpec.of());
        NaruPlan plan = NaruPlanExtension.plans(session).createPlan("goal",
                List.of(NaruPlanItemSpec.of("a", "first")));

        NElement items = NElement.ofArrayBuilder().add(
                NElement.ofObjectBuilder()
                        .set("key", NElement.ofString("b"))
                        .set("description", NElement.ofString("second"))
                        .set("dependsOn", NElement.ofArrayBuilder()
                                .add(NElement.ofString("a")).build())
                        .set("validator", NElement.ofString("user_approval"))
                        .build()).build();
        Map<String, NElement> args = new LinkedHashMap<>();
        args.put("plan_id", NElement.ofString(plan.id()));
        args.put("items", items);
        String result = new PlanAddTool().execute(new NaruToolCallContextImpl(args, task));

        assertTrue(result.startsWith("Items added to plan"), result);
        NaruPlan updated = NaruPlanExtension.plans(session).findPlan(plan.id()).get();
        assertEquals(2, updated.items().size());
        NaruPlanItem second = updated.items().get(1);
        assertEquals("b", updated.keyOf(second.id()));
        assertEquals(List.of(updated.items().get(0).id()), second.dependsOn());
        assertEquals(NaruPlanValidatorKind.USER_APPROVAL, second.validator());
    }
}
