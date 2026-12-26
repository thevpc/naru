package net.thevpc.naru.ext.tools.perm;

import net.thevpc.naru.api.access.NaruAccessDecision;
import net.thevpc.naru.api.access.NaruAccessEffect;
import net.thevpc.naru.api.access.NaruAccessPolicy;
import net.thevpc.naru.api.access.NaruAccessPolicyListener;
import net.thevpc.naru.api.access.NaruAccessRequest;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruActor;
import net.thevpc.naru.api.access.NaruActorKind;
import net.thevpc.naru.api.access.NaruPermissionRule;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.access.NaruPermissionStore;
import net.thevpc.naru.api.access.NaruSubject;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruSessionListener;
import net.thevpc.naru.api.agent.NaruTaskConfig;
import net.thevpc.naru.api.registry.NaruSessionExtension;
import net.thevpc.naru.api.scheduler.NaruEvent;
import net.thevpc.naru.api.spawn.NaruSpawnContext;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.util.NLiteral;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/**
 * Makes the access policy manageable: loads the committed project rules,
 * persists the dynamic ones, installs the built-in safe defaults, and reacts to
 * the events that add, remove or rescope a rule.
 *
 * <p>The policy itself lives on the session ({@code NaruSession.accessPolicy()}),
 * because it is a cross-cutting concern the core and every domain consults. This
 * extension is only its <em>management surface</em>: it knows where rules are
 * stored, when to reload them, and it is what the {@code /permission} directive
 * and the {@code permission_*} tools speak to after the policy itself. Removing
 * this jar leaves the enforcement intact and only removes the ability to
 * read and edit rules from the shell.
 *
 * <p><b>Event-driven rules (M5).</b> The extension is also a
 * {@link NaruSessionListener}, so a rule can be injected by firing an event
 * rather than by calling an API or a directive:
 * <ul>
 *   <li>{@code /fire perm.grant id=… type=file pattern=src/** actions=r,w effect=allow}
 *       installs a rule ({@code perm.revoke id=…} removes it,
 *       {@code perm.default effect=deny} flips the fallback).</li>
 *   <li>A task spawned as an <em>agent</em> gets a scoped rule (source
 *       {@code perm:spawn:<id>}) confining it to read-only until an operator
 *       grants more; the rule is dropped when the task dies.</li>
 * </ul>
 * The built-in safe defaults are declared with {@code addBuiltin} and installed
 * on session start; see {@link NaruPermissionsBuiltins}.
 *
 * <p>Because {@code load(state)} runs before {@code onSessionStart()}, a resumed
 * session restores its dynamic rules first and the committed project rules are
 * appended after them. Evaluation is first-match-wins, so the session's rules
 * take precedence: a user may tighten or loosen the committed baseline for one
 * session, while a fresh session starts from the committed file alone. Built-ins
 * sit ahead of both.
 */
public class NaruPermissionsExtension implements NaruSessionExtension, NaruSessionListener,
        NaruPermissionStore, NaruAccessPolicyListener {

    /** One denied (or approval-gated) decision kept for {@code /permission doctor}. */
    public record DenialAudit(String actor, String action, String resourceType, String locator,
                              String effect, String ruleId, String reason, long taskId, Instant at) {
    }

    private static final int MAX_RECENT_DENIALS = 100;
    private final Deque<DenialAudit> recentDenials = new ArrayDeque<>();

    public static final String NAME = "permissions";

    // The tags are declared once, in the API, so a host that looks this extension up by type and a
    // host that never sees this class agree on what a rule's origin means.
    /** Rules that ship with the build (the {@link NaruPermissionsBuiltins}). */
    public static final String SOURCE_CORE = NaruPermissionStore.SOURCE_CORE;
    /** Rules loaded from the project file. */
    public static final String SOURCE_PROJECT = NaruPermissionStore.SOURCE_PROJECT;
    /** Rules added at runtime and kept in the session state. */
    public static final String SOURCE_SESSION = NaruPermissionStore.SOURCE_SESSION;
    /** Rules scoped to a spawned task; removed when the task dies. */
    public static final String SOURCE_SPAWN_PREFIX = NaruPermissionStore.SOURCE_SPAWN_PREFIX;

    private volatile NaruSession session;
    private volatile NaruPermissionsRuleStore store;
    private volatile boolean registered;
    private volatile boolean closed;
    private java.util.concurrent.ScheduledExecutorService expiryScheduler;

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public int order() {
        return 200;
    }

    public NaruPermissionsRuleStore store() {
        return store;
    }

    @Override
    public void open(NaruSession session) {
        this.session = session;
        this.closed = false;
        if (this.store == null) {
            this.store = new NaruPermissionsRuleStore(session);
        }
        if (!registered) {
            session.addSessionListener(this);
            session.accessPolicy().addListener(this);
            registered = true;
        }
        if (isEnabled(session)) {
            installBuiltins(session);
        }
    }

    @Override
    public void load(NaruSession session, NElement state) {
        this.session = session;
        if (this.store == null) {
            this.store = new NaruPermissionsRuleStore(session);
        }
        store.loadSessionRules(state);
    }

    @Override
    public NElement save(NaruSession session) {
        NaruPermissionsRuleStore s = store;
        return s == null ? null : s.saveSessionRules();
    }

    @Override
    public void onSessionStart(NaruSession session) {
        initStore(session);
        if (!isEnabled(session)) {
            return;
        }
        // A session-level default effect is the fallback posture; the project file
        // still wins, because it is applied after this and is the committed policy.
        NElement configured = session.getSessionEnv("naru.perm.defaultEffect").orNull();
        if (configured != null) {
            session.accessPolicy().defaultEffect(
                    NaruPermissionsUtil.parseEffect(NaruTaskConfig.toText(configured)));
        }
        installBuiltins(session);
        store.loadProjectRules();
        firePolicyLoaded(session, "start");
    }

    @Override
    public void onSessionReloaded(NaruSession session) {
        initStore(session);
        if (!isEnabled(session)) {
            return;
        }
        installBuiltins(session);
        store.loadProjectRules();
        firePolicyLoaded(session, "reload");
    }

    @Override
    public void onSessionDirChanged(NaruSession session, NPath oldSessionDir, NPath newSessionDir) {
        NaruPermissionsRuleStore s = initStore(session);
        if (!isEnabled(session)) {
            return;
        }
        // Relative patterns are resolved against the task's current project dir at
        // check time, so nothing has to be rewritten; only the file location moved.
        s.loadProjectRules();
        firePolicyLoaded(session, "session-dir-change");
    }

    @Override
    public void onSpawned(NaruSession session, NaruTask task, NaruSpawnContext context) {
        if (session == null || task == null || !isEnabled(session)) {
            return;
        }
        NaruActor actor = task.currentActor();
        if (actor != null && actor.isAgent()) {
            installSpawnConfinement(session, task, actor);
        }
    }

    @Override
    public void onTaskDeregistered(NaruSession session, long taskId) {
        NaruSession s = session != null ? session : this.session;
        if (s == null) {
            return;
        }
        s.accessPolicy().removeRules(SOURCE_SPAWN_PREFIX + taskId);
    }

    // ── event reactions ─────────────────────────────────────────────────────

    @Override
    public void onEventAppended(NaruEvent event) {
        NaruSession s = this.session;
        if (event == null || s == null || !isEnabled(s)) {
            return;
        }
        switch (event.name()) {
            case NaruPermissionsEvents.GRANT -> handleGrant(s, event.payload());
            case NaruPermissionsEvents.REVOKE -> handleRevoke(s, event.payload());
            case NaruPermissionsEvents.DEFAULT -> handleDefault(s, event.payload());
            case NaruEvent.TASK_TERMINATED -> {
                long tid = event.sourceTid();
                if (tid > 0) {
                    s.accessPolicy().removeRules(SOURCE_SPAWN_PREFIX + tid);
                }
            }
            default -> {
            }
        }
    }

    @Override
    public void sessionStarted(NaruSession session) {
        // policy loading already happens in onSessionStart; nothing to do here
    }

    @Override
    public void sessionStopped(NaruSession session) {
    }

    private void handleGrant(NaruSession s, Map<String, NElement> payload) {
        NaruPermissionsDirectiveProvider.Parsed p = NaruPermissionsDirectiveProvider.Parsed.of(payload);
        String id = p.one("id");
        if (id == null) {
            id = p.one("rule");
        }
        NaruPermissionRule installed = s.accessPolicy().putRule(
                NaruPermissionsDirectiveProvider.buildRule(id, p, null));
        String installedId = installed.id();
        if (installedId != null && p.one("index") != null) {
            try {
                s.accessPolicy().moveRule(installedId, Integer.parseInt(p.one("index")));
            } catch (RuntimeException ignored) {
                // an out-of-range index must not fail the event; the rule is installed
            }
        }
        String ttlText = p.one("ttlMs");
        if (ttlText != null) {
            long ttlMs = NLiteral.of(ttlText).asLong().orElse(-1L);
            if (ttlMs > 0L && installedId != null) {
                scheduleRuleExpiry(s, installedId, installed, ttlMs);
            }
        }
    }

    private java.util.concurrent.ScheduledExecutorService expiryScheduler() {
        synchronized (this) {
            if (expiryScheduler == null || expiryScheduler.isShutdown()) {
                expiryScheduler = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "naru-permissions-expiry-" + System.identityHashCode(this));
                    t.setDaemon(true);
                    return t;
                });
            }
            return expiryScheduler;
        }
    }

    private void scheduleRuleExpiry(NaruSession s, String id, NaruPermissionRule installed, long delayMs) {
        try {
            expiryScheduler().schedule(() -> {
                if (closed) {
                    return;
                }
                try {
                    NaruPermissionRule current = s.accessPolicy().rule(id).orNull();
                    if (current == installed) {
                        s.accessPolicy().removeRule(id);
                    }
                } catch (RuntimeException ignored) {
                    // a session that has stopped no longer needs the expiry applied
                }
            }, delayMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // extension closed between the grant and scheduling
        }
    }

    private void handleRevoke(NaruSession s, Map<String, NElement> payload) {
        String id = NaruPermissionsDirectiveProvider.Parsed.of(payload).one("id");
        if (id != null) {
            s.accessPolicy().removeRule(id);
        }
    }

    private void handleDefault(NaruSession s, Map<String, NElement> payload) {
        String effect = NaruPermissionsDirectiveProvider.Parsed.of(payload).one("effect");
        if (effect != null) {
            s.accessPolicy().defaultEffect(NaruPermissionsUtil.parseEffect(effect));
        }
    }

    // ── policy audit (M7) ───────────────────────────────────────────────────

    @Override
    public void onDecision(NaruAccessRequest request, NaruAccessDecision decision) {
        if (decision == null || decision.allowed()) {
            return;
        }
        NaruSession s = this.session;
        if (s == null || !isEnabled(s) || request == null) {
            return;
        }
        DenialAudit audit = new DenialAudit(
                request.actor() == null ? "<unknown>" : request.actor().toString(),
                request.action() == null ? "?" : request.action().id(),
                request.resource() == null ? "?" : request.resource().type().id(),
                request.resource() == null ? "" : request.resource().locator(),
                decision.effect() == null ? "deny" : decision.effect().name().toLowerCase(),
                decision.matchedRule().map(NaruPermissionRule::id).orNull(),
                decision.reason(),
                request.task() == null ? -1L : request.task().id(),
                Instant.now());
        synchronized (recentDenials) {
            recentDenials.addLast(audit);
            while (recentDenials.size() > MAX_RECENT_DENIALS) {
                recentDenials.removeFirst();
            }
        }
        try {
            Map<String, NElement> payload = new java.util.LinkedHashMap<>();
            payload.put("actor", NElement.ofString(audit.actor()));
            payload.put("action", NElement.ofString(audit.action()));
            payload.put("resourceType", NElement.ofString(audit.resourceType()));
            payload.put("locator", NElement.ofString(audit.locator()));
            payload.put("effect", NElement.ofString(audit.effect()));
            if (audit.ruleId() != null) {
                payload.put("ruleId", NElement.ofString(audit.ruleId()));
            }
            if (audit.reason() != null) {
                payload.put("reason", NElement.ofString(audit.reason()));
            }
            if (audit.taskId() > 0) {
                payload.put("taskId", NElement.ofLong(audit.taskId()));
            }
            s.fireEvent(NaruPermissionsEvents.DENIED, payload);
        } catch (RuntimeException ignored) {
            // audit reporting must never turn a denial into a crash
        }
    }

    /** The most recent denied decisions, oldest first (bounded). */
    public List<DenialAudit> recentDenials() {
        synchronized (recentDenials) {
            return new ArrayList<>(recentDenials);
        }
    }

    public void clearRecentDenials() {
        synchronized (recentDenials) {
            recentDenials.clear();
        }
    }

    private void firePolicyLoaded(NaruSession session, String reason) {
        try {
            session.fireEvent(NaruPermissionsEvents.POLICY_LOADED,
                    Map.of("reason", NElement.ofString(reason)));
        } catch (RuntimeException ignored) {
            // an event log that cannot append must not stop policy loading
        }
    }

    // ── spawn confinement ───────────────────────────────────────────────────

    /**
     * Confines a freshly spawned agent to read-only: write, execute and delete
     * must be granted explicitly. Scoped to the child's own actor and tagged
     * {@code perm:spawn:<taskId>} so it disappears with the task.
     */
    void installSpawnConfinement(NaruSession session, NaruTask task, NaruActor actor) {
        String source = SOURCE_SPAWN_PREFIX + task.id();
        NaruPermissionRule rule = new NaruPermissionRule()
                .id(source)
                .resourceType(NaruResourceType.ANY)
                .actions(NaruAction.WRITE, NaruAction.EXECUTE, NaruAction.DELETE)
                .subjects(NaruSubject.actor(actor.id()))
                .actorKind(NaruActorKind.AGENT)
                .effect(NaruAccessEffect.DENY)
                .source(source)
                .description("spawned agent " + actor.id()
                        + " must be granted write/execute/delete explicitly");
        session.accessPolicy().putRule(rule);
    }

    private void installBuiltins(NaruSession session) {
        if (isBuiltinsEnabled(session)) {
            NaruPermissionsBuiltins.install(session.accessPolicy());
        }
    }

    // ── lifecycle helpers ───────────────────────────────────────────────────

    @Override
    public void close() {
        // Unsubscribe only. The store is deliberately kept: close() runs during the
        // session stop, and a save() that arrives after it must still be able to hand
        // back the rules. The extension is discarded with the registry either way.
        closed = true;
        synchronized (this) {
            if (expiryScheduler != null) {
                expiryScheduler.shutdownNow();
                expiryScheduler = null;
            }
        }
        NaruSession s = session;
        if (s != null && registered) {
            try {
                s.removeSessionListener(this);
                s.accessPolicy().removeListener(this);
            } catch (RuntimeException ignored) {
                // a session that is already stopped refuses new listener edits; the
                // listener dies with it, so there is nothing to clean up
            }
        }
        registered = false;
    }

    private NaruPermissionsRuleStore initStore(NaruSession session) {
        this.session = session;
        NaruPermissionsRuleStore s = this.store;
        if (s == null) {
            s = new NaruPermissionsRuleStore(session);
            this.store = s;
        }
        return s;
    }

    /** {@code naru.perm.enabled=false} turns the whole feature off without uninstalling it. */
    private static boolean isEnabled(NaruSession session) {
        Object v = session.getSessionEnv("naru.perm.enabled").orNull();
        return v == null || NLiteral.of(v).asBoolean().orElse(true);
    }

    /** {@code naru.perm.builtins=false} turns off the safe defaults, keeping the rest. */
    static boolean isBuiltinsEnabled(NaruSession session) {
        Object v = session.getSessionEnv("naru.perm.builtins").orNull();
        return v == null || NLiteral.of(v).asBoolean().orElse(true);
    }

    /** The store of the installed extension, or null when the module is absent. */
    public static NaruPermissionsRuleStore store(NaruSession session) {
        if (session == null || session.registry() == null) {
            return null;
        }
        return session.registry().extension(NAME, NaruPermissionsExtension.class)
                .map(NaruPermissionsExtension::store)
                .orNull();
    }

    // ── NaruPermissionStore: the API surface a host edits through ─────────────
    //
    // Everything here delegates to the same store the /permission directive and the permission_*
    // tools use, so a desktop Save and a terminal reload cannot disagree about the format. The
    // session is taken from the extension instance rather than an argument: the registry guarantees
    // one instance per session, and a host reaches this object through that session's registry.

    @Override
    public NPath projectFile() {
        NaruPermissionsRuleStore s = store;
        return s == null ? null : s.projectFile();
    }

    @Override
    public List<NaruPermissionRule> readProjectRules() {
        NaruPermissionsRuleStore s = store;
        return s == null ? List.of() : s.readProjectRules();
    }

    @Override
    public NaruAccessEffect readProjectDefaultEffect(NaruAccessEffect fallback) {
        NaruPermissionsRuleStore s = store;
        return s == null ? fallback : s.readProjectDefaultEffect(fallback);
    }

    @Override
    public String reloadProjectRules() {
        NaruSession s = session;
        if (s == null) {
            return "the permissions extension is not bound to a session";
        }
        if (!isEnabled(s)) {
            return "naru.perm.enabled=false, so the project policy is not being applied";
        }
        initStore(s);
        NaruPermissionsRuleStore st = store;
        if (st == null) {
            return "no store for this session";
        }
        st.loadProjectRules();
        firePolicyLoaded(s, "reload");
        return null;
    }

    @Override
    public String writeProjectRules(List<NaruPermissionRule> rules, NaruAccessEffect defaultEffect) {
        NaruPermissionsRuleStore s = store;
        if (s == null && session != null) {
            s = initStore(session);
        }
        return s == null ? "the permissions extension is not bound to a session"
                : s.writeProjectRules(rules, defaultEffect);
    }
}
