package net.thevpc.naru.ext.tools.plan;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.registry.NaruConfigKey;
import net.thevpc.naru.api.registry.NaruConfigKeyProvider;

import java.util.List;

/** Configuration keys read by the plan dispatcher and validators. */
public class NaruPlanConfigKeysProvider implements NaruConfigKeyProvider {

    @Override
    public String name() {
        return "plan";
    }

    @Override
    public List<NaruConfigKey> configKeys(NaruSession session) {
        return List.of(
                NaruConfigKey.of("plan.maxAttempts",
                        "maximum executor attempts per plan item before it is marked failed"),
                NaruConfigKey.of("plan.maxConcurrency",
                        "maximum number of plan item tasks executing at once")
        );
    }
}
