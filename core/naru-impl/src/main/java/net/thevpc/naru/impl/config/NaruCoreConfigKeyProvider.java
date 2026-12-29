package net.thevpc.naru.impl.config;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.registry.NaruConfigKey;
import net.thevpc.naru.api.registry.NaruConfigKeyProvider;
import net.thevpc.naru.api.spawn.NaruSpawnPolicy;
import net.thevpc.naru.impl.engine.NaruModelPolicy;

import java.util.List;

/**
 * The configuration keys the core runtime itself reads: the task loop, the
 * session store and the hooks. Every other module declares its own keys next to
 * the code that consumes them (see the {@code Naru*ConfigKeysProvider} classes
 * of the extensions); this one is the baseline every build understands.
 */
public class NaruCoreConfigKeyProvider implements NaruConfigKeyProvider {

    @Override
    public String name() {
        return "core";
    }

    @Override
    public List<NaruConfigKey> configKeys(NaruSession session) {
        return List.of(
                NaruConfigKey.of("maxSteps",
                        "maximum steps (model turns) a task runs before it must stop"),
                NaruConfigKey.of("trace",
                        "enable per-statement trace logging for this session").withValues("true", "false"),
                NaruConfigKey.of(NaruSpawnPolicy.ENV_CONFIG_POLICY,
                        "default spawn policy applied when a new task is spawned"),
                NaruConfigKey.of("session.store",
                        "session store backend; also settable with -Dnaru.session.store=..."),
                NaruConfigKey.of("session.defaultScope",
                        "visibility used when saving session state").withValues("private", "public"),
                NaruConfigKey.of("naru.hooks.initOnCd",
                        "run the init hooks when the project directory changes").withValues("true", "false"),
                NaruConfigKey.of("naru.tags.effectAnd",
                        "how 'effect' tags combine on a task").withValues("on", "warn", "off"),
                // The policy axis of model visibility. The view axis — what a panel lists —
                // is the desktop's own state; these keys decide what any session may use.
                NaruConfigKey.of(NaruModelPolicy.ALLOW_PROVIDERS,
                        "comma-separated provider ids that are the only ones allowed; empty allows all"),
                NaruConfigKey.of(NaruModelPolicy.DENY_PROVIDERS,
                        "comma-separated provider ids that are refused even under the allow-list"),
                NaruConfigKey.of(NaruModelPolicy.DENY_MODELS,
                        "comma-separated provider/model keys refused individually"),
                NaruConfigKey.of(NaruModelPolicy.LOCAL_ONLY,
                        "allow only models served from a local endpoint").withValues("true", "false"),
                NaruConfigKey.of("naru.snapshots.enabled",
                        "snapshot project files with each committed session version").withValues("true", "false"),
                NaruConfigKey.of("naru.snapshots.maxFiles",
                        "maximum files captured in one project snapshot; larger trees skip the snapshot"),
                NaruConfigKey.of("naru.snapshots.maxBytes",
                        "maximum bytes captured in one project snapshot; larger trees skip the snapshot"),
                NaruConfigKey.of("references",
                        "named external path references: map of alias to path or {git, ref, description}"),
                NaruConfigKey.of("naru.server.tags",
                        "tool tags granted to HTTP/ACP/IDE server sessions; comma-separated, 'none' for text-only, default is the full dev harness")
        );
    }
}