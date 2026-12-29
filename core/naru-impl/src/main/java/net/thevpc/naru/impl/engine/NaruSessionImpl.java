package net.thevpc.naru.impl.engine;

import net.thevpc.naru.api.agent.*;
import net.thevpc.naru.api.mode.NaruPromptMode;
import net.thevpc.naru.api.model.*;
import net.thevpc.naru.api.registry.NaruDirective;
import net.thevpc.naru.api.registry.NaruTool;
import net.thevpc.naru.api.registry.NaruToolTag;
import net.thevpc.naru.api.registry.NaruToolset;
import net.thevpc.naru.api.registry.NaruHibernationPolicy;
import net.thevpc.naru.api.routine.NaruRoutine;
import net.thevpc.naru.api.scheduler.*;
import net.thevpc.naru.api.store.*;
import net.thevpc.naru.api.stmt.NaruStatement;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.spawn.NaruSpawnPolicy;
import net.thevpc.naru.api.spawn.NaruSpawnResolution;
import net.thevpc.naru.api.spawn.NaruSpawnSeed;
import net.thevpc.naru.api.spawn.NaruSpawnStrategy;


import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.api.access.NaruAccessPolicy;
import net.thevpc.naru.api.access.NaruActor;
import net.thevpc.naru.api.access.NaruPrincipal;
import net.thevpc.naru.impl.access.NaruAccessPolicyImpl;
import net.thevpc.naru.api.registry.NaruRegistry;
import net.thevpc.naru.api.registry.NaruSessionExtension;
import net.thevpc.naru.impl.engine.spawn.NaruSpawnContextImpl;
import net.thevpc.naru.impl.engine.spawn.NaruSpawnPlanner;
import net.thevpc.naru.impl.registry.NaruRegistryImpl;
import net.thevpc.naru.impl.engine.routine.NaruRoutineMem;
import net.thevpc.naru.impl.engine.routine.RoutineHelper;
import net.thevpc.naru.impl.engine.scheduler.NaruSchedulerImpl;
import net.thevpc.naru.impl.engine.scheduler.NaruSessionEventLogImpl;
import net.thevpc.naru.impl.engine.scheduler.NaruTaskImpl;
import net.thevpc.naru.impl.store.NaruStoreFactory;
import net.thevpc.naru.impl.util.ImplNaruUtils;
import net.thevpc.nuts.concurrent.NCallable;
import net.thevpc.nuts.elem.*;
import net.thevpc.nuts.io.*;
import net.thevpc.nuts.log.NMsgIntent;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.time.NDuration;
import net.thevpc.nuts.util.*;
import net.thevpc.nuts.collections.NMaps;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import net.thevpc.naru.impl.interaction.NaruTerminalInteraction;

public class NaruSessionImpl implements NaruSession, NToElement {
    private final NaruWorkspace workspace;
    /**
     * public|private
     */
    private NaruVisibility visibility = NaruVisibility.PRIVATE;
    private NaruModelConfig model;
    private final Set<NPath> alreadyLoadedFiles = new HashSet<>();

    private final NaruSessionStoreManagerImpl sessionStoreManager;
    /**
     * Where this session's state is written and read from.
     *
     * <p>Resolved once, at construction, from the store SPI. Nothing else in the engine
     * knows which store this is -- the layout, the file names and the scope roots all live
     * behind this one object, which is what makes swapping the backend a configuration
     * change rather than a code change.
     */
    private final NaruSessionStore store;

    private String uuid = UUID.randomUUID().toString();
    /**
     * The human label, or null when this session has not been labelled yet. Null is not a
     * state a caller may observe: {@link #name()} mints a placeholder on first read. It is
     * the state a loaded record is in before the counter has been consulted, which is why it
     * cannot simply be a field initializer -- a resumed session must keep its stored name.
     */
    private String name;
    private NaruSessionNameSource nameSource;
    private Instant creationInstant = Instant.now();
    private Instant modificationInstant = creationInstant;
    private long storeVersion;
    // Add to NaruSessionImpl fields:
    //use NOptional because ConcurrentHashMap cannot support null
    private final Map<String, NOptional<NElement>> env = new ConcurrentHashMap<>();
    /** Original outcomes of idempotent turns, persisted in session metadata. */
    private final Map<String, NaruTurnResult> turnOutcomes = new ConcurrentHashMap<>();
    private final AtomicLong maxTaskId = new AtomicLong(0);
    private long foregroundTaskId;
    private final Map<Long, NaruTask> tasks = new ConcurrentHashMap<>();
    private final Map<Long, String> persistedTaskStates = new HashMap<>();
    /** Per task, the history the store holds; see {@link PersistedHistory}. */
    private final Map<Long, PersistedHistory> persistedHistories = new ConcurrentHashMap<>();
    private final Map<Long, Set<String>> persistedTaskMessageIds = new HashMap<>();
    private final Map<String, String> persistedRoutineStates = new HashMap<>();
    private final Map<String, String> persistedExtensionStates = new HashMap<>();
    private NPath workingDir;
    /**
     * Root directory of the project being worked on.
     */
    private NPath sessionDir;
    /**
     * The project this session belongs to, or null. A grouping label: storage, session
     * directory and user are untouched by it after creation.
     */
    private String projectId;
    /**
     * The opaque user string, or null. A filter label, distinct from the {@link #user}
     * principal and persisted in the session header beside {@code projectId}.
     */
    private String userName;
    private final NaruScheduler scheduler;
    // session has one dedicated readline thread, parked until needed
    private boolean running = false;
    private final NaruRegistry registry;
    private String systemPrompt;
    private final NaruSessionEventLog eventLog;
    private final NaruSessionListener sessionListener;
    /**
     * The task the {@link net.thevpc.naru.api.agent.NaruSessionBuilder} created at build time,
     * which {@link #run()} starts. The builder creates its task eagerly so that mode and
     * foreground can be set on it, before the session ever runs.
     */
    private NaruTask configuredTask;
    private boolean ranTask;
    /**
     * Guards against the reentrant stop() that killing the last live task provokes.
     */
    private volatile boolean stopping;
    private final List<NaruSessionListener> sessionListeners = new CopyOnWriteArrayList<>();
    /**
     * How this session reaches its user. Owns any input thread and all presentation, so
     * a headless session runs with none of it.
     */
    private final NaruInteraction interaction;
    private final Map<String, NaruInputRequest> pendingInputRequests = new ConcurrentHashMap<>();
    private boolean resumedFromStore;
    private boolean deferTaskCheckpoints;
    private boolean checkpointEachMessage = true;
    /** True while a version restore writes the restored state back to the live store. */
    private boolean restoringVersion;
    /**
     * Observers of provider-reported usage. Not persisted, and not part of session state:
     * an extension that wants usage across a reload re-registers in open().
     */
    private final List<NaruSessionUsageListener> usageListeners = new CopyOnWriteArrayList<>();
    /**
     * Observers of full model call request/response. Not persisted, and not part of session state:
     * an extension that wants inspection across a reload re-registers in open().
     */
    private final List<NaruModelCallListener> modelCallListeners = new CopyOnWriteArrayList<>();
    private boolean stopped;
    private final Map<String, NaruRoutine> routines = new ConcurrentHashMap<>();
    private NaruSessionScope loadTimeScope;
    private int schedulerThreadCount = 1;
    private volatile long schedulerThrottleDelayMs = 500;
    /**
     * Rows displayed by the last '/model' listing, in display order. Kept so that
     * '/model use <n>' resolves against the very same rows the user saw, even when
     * the listing was filtered (--free, --provider, keyword) and therefore renumbered.
     */
    private volatile List<NaruModelKey> listedModels = Collections.emptyList();
    /**
     * Instance ids materialized from the registration store into the registry.
     * Kept so a reload can remove exactly what it previously added — never a
     * built-in provider that happens to share the id.
     */
    private final Set<String> registrationInstanceIds = new HashSet<>();
    /**
     * Named spawn policies defined by {@code /spawn-policy}, typically from an init
     * script. Deliberately in-memory and never persisted: a policy is re-declared on every
     * session start, which keeps a named policy in lock-step with the script that defines
     * it.
     */
    private final Map<String, NaruSpawnPolicy> spawnPolicies = new LinkedHashMap<>();
    /**
     * Cached deprecated init-on-cd flag; null until first read. See
     * {@link #isInitOnCdEnabled()}.
     */
    private Boolean initOnCdEnabled;
    private boolean initOnCdWarned;
    /**
     * Cached effect-tag AND mode: {@code "on"}, {@code "warn"} or {@code "off"} (default);
     * null until first read. See {@link #isEffectTagAndEnabled()}.
     */
    private String effectTagAndMode;
    private boolean effectTagAndWarned;
    /**
     * The principal this session runs for. Resolved lazily from the OS user when
     * unset, so a single-user host never has to name one and a multi-user host
     * sets it at build time.
     */
    private volatile NaruPrincipal user;
    /**
     * {@link #user} as an acting principal; resolved lazily alongside it.
     */
    private volatile NaruActor userActor;
    /**
     * The one transversal access policy for the session. Empty and default-ALLOW,
     * so introducing it changes nothing until a rule is added.
     */
    private final NaruAccessPolicyImpl accessPolicy = new NaruAccessPolicyImpl();



    public NaruSessionImpl(NaruWorkspace workspace, NPath sessionDir, NaruInteraction interaction, boolean configureDefaults
            , NaruSessionListener sessionListener
            , Predicate<NaruDirective> directiveFilter
            , Predicate<NaruTool> toolFilter
            , Predicate<NaruToolTag> tagFilter
    ) {
        this(workspace, sessionDir, interaction, configureDefaults, sessionListener,
                directiveFilter, toolFilter, tagFilter, null, null);
    }

    public NaruSessionImpl(NaruWorkspace workspace, NPath sessionDir, NaruInteraction interaction, boolean configureDefaults
            , NaruSessionListener sessionListener
            , Predicate<NaruDirective> directiveFilter
            , Predicate<NaruTool> toolFilter
            , Predicate<NaruToolTag> tagFilter
            , NaruModelFilter modelFilter
    ) {
        this(workspace, sessionDir, interaction, configureDefaults, sessionListener,
                directiveFilter, toolFilter, tagFilter, modelFilter, null);
    }

    public NaruSessionImpl(NaruWorkspace workspace, NPath sessionDir, NaruInteraction interaction, boolean configureDefaults
            , NaruSessionListener sessionListener
            , Predicate<NaruDirective> directiveFilter
            , Predicate<NaruTool> toolFilter
            , Predicate<NaruToolTag> tagFilter
            , NaruModelFilter modelFilter
            , NaruSessionStore storeOverride
    ) {
        this.workspace = workspace;
        // a session created without a stated preference gets the desktop one, which is
        // what every caller did before this seam existed
        this.interaction = interaction == null ? new NaruTerminalInteraction() : interaction;
        this.sessionDir = sessionDir.normalize();
        this.workingDir = sessionDir.normalize();
        this.sessionStoreManager = new NaruSessionStoreManagerImpl(this);
        this.store = storeOverride == null ? NaruStoreFactory.open(storeConfig(), storeName(), workspace.classLoader()) : storeOverride;
        this.registry = new NaruRegistryImpl(this, directiveFilter, toolFilter, tagFilter, modelFilter, workspace.classLoader());
        this.sessionListener = sessionListener;
        this.scheduler = new NaruSchedulerImpl(this);
        this.eventLog = new NaruSessionEventLogImpl(new NaruEventLogListener() {
            @Override
            public void onEventAppended(NaruEvent newEvent) {
                NaruTask t = findTask(newEvent.sourceTid()).orNull();
                if (t != null) {
                    t.addHistory(NaruMessage.engine(NMsg.ofC("[%s] fire %s", newEvent.sourceTid(), newEvent).asDebug().withIntent(NMsgIntent.PROGRESS)));
                } else {
                    log(NaruLogMode.SCHEDULER, NMsg.ofC("[%s/dead] fire %s", newEvent.sourceTid(), newEvent).asDebug().withIntent(NMsgIntent.PROGRESS));
                }
                if (sessionListener != null) {
                    sessionListener.onEventAppended(newEvent);
                }
                for (NaruSessionListener listener : sessionListeners) {
                    listener.onEventAppended(newEvent);
                }
            }
        });
        if (configureDefaults) {
            ((NaruRegistryImpl) registry).registerDefaults();
        }
        // registrations become provider instances: each id in the store is registered
        // under its own name, so its models list as <id>/<model> and resolve with the
        // registration's own configuration (design doc §6)
        reloadRegistrations();
        // A brand new session has no state to restore, but extensions still have to be
        // brought up: one may need the session to resolve anything at all. The SPI
        // promises open() runs before any task does, and a fresh session runs tasks too.
        openSessionExtensions();
    }

    @Override
    public NaruSession throttleDelay(long ms) {
        this.schedulerThrottleDelayMs = ms;
        return this;
    }

    @Override
    public NaruPrincipal user() {
        NaruPrincipal u = user;
        if (u == null) {
            synchronized (this) {
                u = user;
                if (u == null) {
                    u = NaruPrincipal.user(System.getProperty("user.name", "user"));
                    user = u;
                }
            }
        }
        return u;
    }

    /**
     * Overrides the owner, typically from the builder. Applied before any task is created.
     */
    public NaruSessionImpl user(NaruPrincipal u) {
        this.user = u;
        this.userActor = u == null ? null : NaruActor.user(u);
        return this;
    }

    @Override
    public NaruActor userActor() {
        NaruActor a = userActor;
        if (a == null) {
            synchronized (this) {
                a = userActor;
                if (a == null) {
                    a = NaruActor.user(user());
                    userActor = a;
                }
            }
        }
        return a;
    }

    public NaruSessionImpl userActor(NaruActor a) {
        this.userActor = a;
        if (a != null) {
            this.user = a.principal();
        }
        return this;
    }

    @Override
    public NaruAccessPolicy accessPolicy() {
        return accessPolicy;
    }

    public int getSchedulerThreadCount() {
        return schedulerThreadCount;
    }

    public NaruSessionImpl setSchedulerThreadCount(int schedulerThreadCount) {
        this.schedulerThreadCount = schedulerThreadCount;
        return this;
    }

    public long getSchedulerThrottleDelayMs() {
        return schedulerThrottleDelayMs;
    }

    public NaruSessionImpl setSchedulerThrottleDelayMs(long schedulerThrottleDelayMs) {
        this.schedulerThrottleDelayMs = schedulerThrottleDelayMs;
        return this;
    }

    private void ensureNotStopped() {
        if (stopped) {
            throw new IllegalStateException("session is stopped");
        }
    }

    public NaruScheduler scheduler() {
        ensureNotStopped();
        return scheduler;
    }

    @Override
    public NaruVisibility getVisibility() {
        return visibility;
    }

    @Override
    public NaruSession setVisibility(NaruVisibility visibility) {
        ensureNotStopped();
        NAssert.requireNamedNonNull(visibility, "visibility");
        if (visibility != NaruVisibility.PUBLIC && visibility != NaruVisibility.PRIVATE) {
            NAssert.requireNamedTrue(false, "valid visibility");
        }
        this.visibility = visibility;
        return this;
    }

    // Accessors
    public NaruSession unsetSessionEnv(String key) {
        ensureNotStopped();
        if (env.containsKey(key)) {
            env.remove(key);
            fireChanged();
        }
        return this;
    }

    @Override
    public List<NaruTask> tasks() {
        ensureNotStopped();
        return new ArrayList<>(tasks.values());
    }

    @Override
    public List<NaruTask> conversationTasks() {
        return tasks.values().stream().filter(NaruTask::isConversation)
                .sorted(Comparator.comparingLong(NaruTask::id)).collect(Collectors.toList());
    }

    @Override
    public NaruTask reactivateTask(long taskId, long expectedVersion) {
        if (stopped) throw new IllegalStateException("session not live; reactivate through a live session activation");
        NaruTask task = tasks.get(taskId);
        if (task == null) throw new IllegalArgumentException("task " + taskId + " not found in this live session");
        if (!task.isCompleted()) return task;
        if (!task.isConversation()) throw new IllegalStateException("task " + taskId + " is a job, not a conversation");
        NaruSessionScope scope = loadTimeScope == null ? scopeForNewState() : loadTimeScope;
        NaruTaskState stored = store.loadTaskSkeleton(uuid(), scope, taskId).orNull();
        long storedVersion = stored == null ? -1 : stored.skeleton().asObject().get()
                .getLongValue("version").orElse(0L);
        if (storedVersion != expectedVersion || task.version() != expectedVersion) {
            throw new IllegalStateException("task " + taskId + " version conflict: expected "
                    + expectedVersion + " but stored version is " + storedVersion);
        }
        ((NaruTaskImpl) task).reactivate(expectedVersion);
        ((NaruSchedulerImpl) scheduler).enqueue(task);
        return task;
    }

    /**
     * The model definition persisted with the session store, if any (restored
     * sessions only). Fresh sessions carry the model through the project env
     * ({@code /model use-global}) instead.
     *
     * <p>Resolution itself -- name lookup, then the tools-capable best fit -- is the
     * task's job now, resolved lazily by {@code NaruTaskImpl#model()}, so neither this
     * accessor nor anything else can throw "missing model" while a task is born.
     */
    public NaruModelConfig sessionModel() {
        return this.model;
    }

    @Override
    public NaruTask newTask(NaruTaskSpec taskBuilder) {
        ensureNotStopped();
        long parentId = taskBuilder.parentId();
        NPath cwd = taskBuilder.workingDirectory();
        NaruTask parent = tasks.get(parentId);
        NaruSpawnPolicy policy = resolveSpawnPolicy(taskBuilder);
        NaruSpawnStrategy strategy = taskBuilder.strategy() == null ? NaruSpawnStrategy.NONE : taskBuilder.strategy();
        NaruSpawnContextImpl spawnContext = new NaruSpawnContextImpl(
                this, parent, taskBuilder,
                taskBuilder.spawnKind() == null ? "task" : taskBuilder.spawnKind(),
                strategy, taskBuilder.windowTurns(), policy, taskBuilder.contract());
        notifySpawn(spawnContext);
        NaruSpawnPlanner.Plan plan = NaruSpawnPlanner.plan(this, taskBuilder, spawnContext);

        long id = maxTaskId.incrementAndGet();
        NaruTaskImpl natuTask = new NaruTaskImpl(id, parent == null ? -1 : parent.id(), this);
        // A task runs as an actor: the one its spec declares, else its parent's (the
        // agent that spawned it), else the session's user. Seeded before any statement
        // is parsed, so every statement created for this task can be stamped right away.
        NaruActor specActor = taskBuilder.actor().orNull();
        NaruActor inheritedActor = parent != null ? parent.currentActor() : userActor();
        natuTask.currentActor(specActor != null ? specActor : inheritedActor);
        natuTask.name(taskBuilder.name());
        if (parent == null) {
            natuTask._setInputMode(NaruInputMode.LINE);
            natuTask._setWorkingDir(plan.workingDir != null ? plan.workingDir : (cwd == null ? workingDir : cwd));
            natuTask._setSessionDir(sessionDir);
            natuTask._setMode(NUtils.firstNonNull(plan.promptMode, taskBuilder.promptMode(), registry().mode(NaruPromptMode.DEFAULT).get()));
            natuTask._setInputBuffer("");
            natuTask._setLastResult(null);
            natuTask._setReturnResult(null);
            // the model is deliberately not resolved here: resolution is the task's
            // own lazy business (NaruTaskImpl#model), so a team laptop with no model
            // installed can still build tasks and report 'no model selected' where
            // the prompt runs, instead of dying at task creation
            natuTask._setModelHint(plan.model);
        } else {
            natuTask._setInputMode(NaruInputMode.LINE);
            natuTask._setWorkingDir(plan.workingDir != null ? plan.workingDir : (cwd == null ? parent.workingDir() : cwd));
            natuTask._setSessionDir(parent.sessionDir());
            // an explicit mode on the spec wins over the inherited one, so that a
            // plan can spawn implement-type executors from a PLANNING parent
            natuTask._setMode(NUtils.firstNonNull(plan.promptMode, taskBuilder.promptMode(), parent.promptMode(), registry().mode(NaruPromptMode.DEFAULT).get()));
            natuTask._setInputBuffer("");
            natuTask._setLastResult(null);
            natuTask._setReturnResult(null);
            // a child inherits its parent's model lazily through NaruTaskImpl#model():
            // whichever owns a model wins, and a child that never picks one follows
            // the parent's resolution instead of taking a snapshot at spawn
            natuTask._setModelHint(plan.model);
        }
        // seeded before the task can run anything, and before the system prompt is built,
        // so a prompt that interpolates an input variable can see it
        for (Map.Entry<String, NElement> entry : taskBuilder.vars().entrySet()) {
            natuTask.setTaskEnv(entry.getKey(), entry.getValue());
        }
        for (Map.Entry<String, NElement> entry : taskBuilder.params().entrySet()) {
            natuTask.setTaskEnv(entry.getKey(), entry.getValue());
        }
        // the resolved spawn seeds, snapshotted here: a child keeps what it was granted at
        // spawn time, so later parent changes never reach it
        for (NaruSpawnSeed<String> tag : plan.resolution.tags()) {
            natuTask._seedToolTagLenient(tag.value());
        }
        for (NaruSpawnSeed<String> exclusion : plan.resolution.exclusions()) {
            natuTask.addToolExclusion(exclusion.value());
        }
        for (Map.Entry<String, NaruSpawnSeed<NElement>> envEntry : plan.resolution.env().entrySet()) {
            natuTask.setTaskEnv(envEntry.getKey(), envEntry.getValue().value());
        }
        for (Map.Entry<String, NaruSpawnSeed<String>> labelEntry : plan.resolution.labels().entrySet()) {
            natuTask.setLabel(labelEntry.getKey(), labelEntry.getValue().value());
        }
        // the context strategy: seed the conversation the child starts with (fork / window /
        // summary). NONE and strategy-less spawns keep an empty conversation, exactly as
        // /start has always behaved.
        if (plan.contextMessages != null && !plan.contextMessages.isEmpty()) {
            natuTask.setHistory(plan.contextMessages);
        }
        natuTask.addSystemHistory(s -> NaruMessage.system(buildSystemPrompt(s)));
        natuTask.runInitHooks(NaruEvent.TASK_SPAWNED);
        // Every statement is stamped with the actor that authored it: the task's actor,
        // which is what carries "user X wrote this" or "user X's agent wrote this" all the
        // way down to where the statement is executed and access is decided.
        NaruActor stmtActor = natuTask.currentActor();
        natuTask.addStatements(
                taskBuilder.statements().stream()
                        .map(x -> natuTask.parseStatement(x).get().injected(true).creatorActor(stmtActor))
                        .toArray(NaruStatement[]::new));
        tasks.put(id, natuTask);
        for (String warning : plan.resolution.warnings()) {
            log(NaruLogMode.SCRIPT, NMsg.ofC("⚠ %s", warning));
        }
        fireSpawnedEvent(natuTask, parent, spawnContext);
        notifySpawned(natuTask, spawnContext);
        return natuTask;
    }

    /**
     * Resolves the named policy a spec references, failing loudly when the name is unknown
     * — a silently ignored policy would change what a spawn grants without saying so.
     */
    private NaruSpawnPolicy resolveSpawnPolicy(NaruTaskSpec taskBuilder) {
        String policyName = taskBuilder.policy();
        if (policyName == null || policyName.isBlank()) {
            return null;
        }
        NaruSpawnPolicy policy = spawnPolicies.get(policyName.trim());
        if (policy == null) {
            throw new IllegalArgumentException(
                    "spawn policy '" + policyName + "' is not defined in this session; "
                            + "define it first, e.g. /spawn-policy " + policyName + " --inherit=tags");
        }
        return policy;
    }

    private void notifySpawn(NaruSpawnContextImpl spawnContext) {
        for (NaruSessionExtension extension : registry.sessionExtensions()) {
            try {
                extension.onSpawn(spawnContext);
            } catch (Exception e) {
                // one broken extension must not cost a spawn
                log(NaruLogMode.SCRIPT, NMsg.ofC(
                        "session extension '%s' failed in onSpawn: %s",
                        extension.name(), e).asError());
            }
        }
    }

    private void notifySpawned(NaruTask task, NaruSpawnContextImpl spawnContext) {
        for (NaruSessionExtension extension : registry.sessionExtensions()) {
            try {
                extension.onSpawned(this, task, spawnContext);
            } catch (Exception e) {
                // one broken extension must not cost a spawn
                log(NaruLogMode.SCRIPT, NMsg.ofC(
                        "session extension '%s' failed in onSpawned: %s",
                        extension.name(), e).asError());
            }
        }
    }

    /**
     * Fires {@link NaruEvent#SESSION_START} and gives each feature its
     * {@link NaruSessionExtension#onSessionStart} callback (WP8). This is where a feature
     * installs session-wide defaults; the workspace-level {@code init.naru} is a script,
     * so it runs at the first task's creation, when there is a task to carry its
     * statements. Every callback is isolated: a broken feature may not cost the session.
     */
    private void notifySessionStart() {
        Map<String, NElement> payload = new LinkedHashMap<>();
        payload.put("sessionDir", sessionDir == null ? null : NElement.of(sessionDir.toString()));
        payload.put("workingDir", workingDir == null ? null : NElement.of(workingDir.toString()));
        for (NaruSessionExtension extension : registry.sessionExtensions()) {
            try {
                extension.onSessionStart(this);
            } catch (Exception e) {
                // one broken extension must not cost the session
                log(NaruLogMode.SCRIPT, NMsg.ofC(
                        "session extension '%s' failed on session start: %s",
                        extension.name(), e).asError());
            }
        }
        fireEvent(NaruEvent.SESSION_START, payload);
    }

    /**
     * Fires {@link NaruEvent#TASK_SPAWNED} with the resolved sets and the source of every
     * item. The payload is provenance text only: observing a spawn event never grants a
     * tag, exclusion or skill — grants are applied directly to the child task before this
     * event is fired, and the event carries no grant channel.
     */
    private void fireSpawnedEvent(NaruTask child, NaruTask parent, NaruSpawnContextImpl spawnContext) {
        NaruSpawnResolution resolution = spawnContext.resolution();
        Map<String, NElement> payload = new LinkedHashMap<>();
        payload.put("child", NElement.of(child.id()));
        payload.put("parent", NElement.of(parent == null ? -1L : parent.id()));
        payload.put("kind", NElement.of(spawnContext.spawnKind()));
        for (String line : resolution.provenanceText()) {
            int i = line.indexOf('=');
            if (i > 0) {
                payload.put(line.substring(0, i), NElement.of(line.substring(i + 1)));
            }
        }
        eventLog.append(new NaruEvent(
                NaruEvent.TASK_SPAWNED,
                payload,
                child.id(),
                parent == null ? -1L : parent.id(),
                Instant.now(),
                NaruEventTargets.ofEveryone(),
                NaruRetentionPolicies.ofDefault()));
    }

    @Override
    public NaruSpawnResolution resolveSpawn(NaruTaskSpec taskBuilder) {
        ensureNotStopped();
        NaruTask parent = tasks.get(taskBuilder.parentId());
        NaruSpawnPolicy policy = resolveSpawnPolicy(taskBuilder);
        NaruSpawnContextImpl spawnContext = new NaruSpawnContextImpl(
                this, parent, taskBuilder,
                taskBuilder.spawnKind() == null ? "task" : taskBuilder.spawnKind(),
                taskBuilder.strategy() == null ? NaruSpawnStrategy.NONE : taskBuilder.strategy(),
                taskBuilder.windowTurns(), policy, taskBuilder.contract());
        notifySpawn(spawnContext);
        NaruSpawnPlanner.plan(this, taskBuilder, spawnContext);
        return spawnContext.resolution();
    }

    @Override
    public void defineSpawnPolicy(NaruSpawnPolicy policy) {
        if (policy == null || policy.name() == null || policy.name().isBlank()) {
            throw new IllegalArgumentException("spawn policy needs a name");
        }
        spawnPolicies.put(policy.name().trim(), policy);
    }

    @Override
    public NOptional<NaruSpawnPolicy> findSpawnPolicy(String name) {
        if (name == null) {
            return NOptional.ofNullable(null);
        }
        return NOptional.ofNullable(spawnPolicies.get(name.trim()));
    }

    @Override
    public Map<String, NaruSpawnPolicy> spawnPolicies() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(spawnPolicies));
    }

    @Override
    public NaruTask run(NaruTaskSpec spec) {
        if (spec == null) {
            throw new IllegalArgumentException("task spec is required");
        }
        if (!isRunning()) {
            throw new IllegalStateException("session is not running; call start() first, or use run()");
        }
        NaruTask task = newTask(spec);
        // newTask leaves a task held, which is what lets a caller configure it before
        // anything executes; a spawned run has no such window, so release it here. No
        // fg() call: foreground decides where interactive input is routed, and hijacking
        // that from a task the host is already talking to would be rude.
        task.unhold();
        return task;
    }

    @Override
    public NaruTask run() {
        if (configuredTask == null) {
            throw new IllegalStateException(
                    "this session was built without a task; use run(NaruTaskSpec) to supply one");
        }
        if (ranTask) {
            // the configured task is one specific invocation; silently running it again would
            // hand back a second result and lose the first without saying so
            throw new IllegalStateException("run() was already called on this session");
        }
        ranTask = true;
        NaruTask task = configuredTask;
        // release the task before starting the session: it is created held, so that a caller
        // can configure it after build() but before anything runs. A task with no statements
        // finishes as soon as it is first ticked, so there is no window to register later.
        task.unhold();
        start();
        return task;
    }

    /**
     * Remembers the task the builder created, so {@link #run()} can run that one rather than
     * creating a second.
     */
    void configuredTask(NaruTask task) {
        this.configuredTask = task;
    }

    public Executor runCallbackExecutor() {
        // the agent is held as the interface type, but the callback pool is an
        // implementation detail that only the impl class owns. Fall back to running
        // callbacks on the calling thread rather than failing a completion outright.
        return workspace instanceof NaruWorkspaceImpl impl
                ? impl.runCallbackExecutor()
                : Runnable::run;
    }

    // ── Helpers ───────────────────────────────────────────────────────────────
    private String buildSystemPrompt(NaruTask task) {
        if (task != null) {
            String agentSystem = net.thevpc.naru.api.agent.NaruTaskConfig.toText(
                    task.getTaskEnv("naru.agent.system", true).orNull());
            if (!NBlankable.isBlank(agentSystem)) {
                return agentSystem.trim();
            }
        }
        String s = systemPrompt();
        if (NBlankable.isBlank(s)) {
            StringBuilder sb = new StringBuilder();
            sb.append("You are NARU (Nuts AI Reasoning Unit), a durable actor-model based multi-task agent.\n");
            if (task.sessionDir() != null) {
                sb.append("Session directory: ").append(task.sessionDir()).append('\n');
            }
            // No "Available tools" line here: the tool list is already part of the
            // request sent to the model, and a spawn-time snapshot would go stale as
            // soon as /tags or /tools change -- two sources of truth for one list.
            return sb.toString();
        }
        return s.trim();
    }


    @Override
    public NOptional<NaruTask> findTask(long tid) {
        // deliberately not guarded on 'stopped'. A lookup is a question, not a command, and
        // the interesting time to ask is precisely when a session has just stopped because
        // its last task finished -- which is also when callers most want to confirm the task
        // is gone. Throwing here made that impossible to express.
        return NOptional.ofNamed(tasks.get(tid), "task " + tid);
    }

    public NaruSession setSessionEnv(String key, NElement value) {
        ensureNotStopped();
        if (env.containsKey(key) && Objects.equals(env.get(key).orNull(), value)) {
            return this;
        }

        env.put(key, NOptional.ofNullable(value));
        fireChanged();
        return this;
    }

    public NOptional<NElement> getSessionEnv(String key) {
        if (env.containsKey(key)) {
            NElement u = env.get(key).get();
            return NOptional.ofNullable(u);
        }
        return NOptional.ofNamedEmpty(key);
    }

    @Override
    public NOptional<NElement> getSessionEnv(String key, boolean inherited) {
        NOptional<NElement> sessionValue = getSessionEnv(key);
        if (sessionValue.isPresent()) {
            return sessionValue;
        }
        if (inherited && workspace != null) {
            // read the agent stores straight from the field: this lookups runs in
            // the scheduler worker too, during shutdown, when agent() would refuse
            // with "session is stopped"
            NaruEnv agentStore = workspace.agentEnv();
            if (agentStore != null) {
                NOptional<NElement> agentValue = agentStore.get(key);
                if (agentValue != null && agentValue.isPresent()) {
                    return NOptional.ofNullable(agentValue.get());
                }
            }
            NaruEnv settings = workspace.env();
            if (settings != null) {
                NOptional<NElement> settingsValue = settings.get(key);
                if (settingsValue != null && settingsValue.isPresent()) {
                    return NOptional.ofNullable(settingsValue.get());
                }
            }
        }
        return NOptional.ofNamedEmpty(key);
    }

    @Override
    public NOptional<NElement> getProjectEnv(String key) {
        ensureNotStopped();
        NaruEnv a = workspace.env();
        return a.get(key);
    }

    @Override
    public NOptional<NElement> getProjectEnv(String key, NaruVisibility visibility) {
        ensureNotStopped();
        NaruEnv a = workspace.env();
        return a.get(key, visibility);
    }

    @Override
    public void setProjectEnv(String key, NElement value, NaruVisibility visibility) {
        ensureNotStopped();
        NaruEnv a = workspace.env();
        a.put(key, value, visibility);
    }


    @Override
    public String name() {
        ensureNotStopped();
        if (name == null) {
            takePlaceholderName();
        }
        return name;
    }

    @Override
    public NaruSessionNameSource nameSource() {
        ensureNotStopped();
        // reading the source means reading the name, and an unnamed session is a placeholder
        name();
        return nameSource;
    }

    @Override
    public NaruSession rename(String newName, NaruSessionNameSource source) {
        ensureNotStopped();
        if (source == null) {
            throw new NIllegalArgumentException(NMsg.ofC("session name source is required"));
        }
        String normalized = NaruSessionNames.normalize(newName);
        String previous = this.name == null ? null : this.name;
        // name and source are written together, in one assignment pair with nothing between
        // them that can throw: a name without its authority would let an automatic title
        // overwrite something a human chose.
        this.name = normalized;
        this.nameSource = source;
        fireChanged();
        fireSessionRenamed(previous, normalized, source);
        return this;
    }

    /**
     * Names this session from the store's counter. Only ever called when no name is held,
     * so the number is spent once per session lifetime; a load of a legacy record that
     * carried no name lands here too, which is what makes an unnamed session readable without
     * any caller having to handle a sentinel.
     */
    private void takePlaceholderName() {
        this.name = "Session " + store.nextSessionNumber();
        this.nameSource = NaruSessionNameSource.PLACEHOLDER;
    }

    /**
     * Reads the stored name, or decides that there isn't one.
     *
     * <p>Two legacy shapes have to be recognised, because both were how "unnamed" was written
     * before {@code nameSource} existed: a blank field and the {@code "NO_NAME"} sentinel.
     * Either becomes a fresh placeholder, so the sentinel cannot come back through a session
     * that was saved before this change. A record that has a name but no source was named by
     * a human -- that is the only way a name could ever have been written -- so it becomes
     * {@code USER}, the safest reading: automatic titling will not touch it.
     */
    private void adoptStoredName(NObjectElement o) {
        String stored = o.getStringValue("name").map(String::strip).orElse("");
        if (stored.isEmpty() || "NO_NAME".equals(stored)) {
            takePlaceholderName();
            return;
        }
        NaruSessionNameSource source = NaruSessionNameSource.parse(o.getStringValue("nameSource").orNull());
        this.name = NaruSessionNames.normalize(stored);
        this.nameSource = source == null ? NaruSessionNameSource.USER : source;
    }

    private void fireSessionRenamed(String oldName, String newName, NaruSessionNameSource source) {
        Map<String, NElement> payload = new LinkedHashMap<>();
        payload.put("uuid", NElement.of(uuid()));
        payload.put("oldName", NElement.of(oldName));
        payload.put("newName", NElement.of(newName));
        payload.put("source", NElement.of(source.name()));
        fireEvent(NaruEvent.SESSION_RENAMED, payload);
        if (sessionListener != null) {
            sessionListener.onSessionRenamed(this, oldName, newName, source);
        }
        for (NaruSessionListener listener : sessionListeners) {
            listener.onSessionRenamed(this, oldName, newName, source);
        }
    }



    @Override
    public Map<String, NaruModelRegistration> registrations() {
        ensureNotStopped();
        NaruRegistrationStore store = registrationStore();
        return store == null ? Map.of() : store.toMap();
    }

    @Override
    public void putRegistration(NaruModelRegistration registration) {
        putRegistration(registration, NaruRegistrationScope.PROJECT);
    }

    @Override
    public void putRegistration(NaruModelRegistration registration, NaruRegistrationScope scope) {
        ensureNotStopped();
        NaruRegistrationStore store = registrationStore();
        if (registration != null && store != null) {
            store.put(registration, scope);
            reloadRegistrations();
            fireChanged();
        }
    }

    @Override
    public boolean removeRegistration(String id) {
        return removeRegistration(id, NaruRegistrationScope.PROJECT);
    }

    @Override
    public boolean removeRegistration(String id, NaruRegistrationScope scope) {
        ensureNotStopped();
        NaruRegistrationStore store = registrationStore();
        boolean removed = store != null && store.remove(id, scope);
        if (removed) {
            reloadRegistrations();
            fireChanged();
        }
        return removed;
    }

    @Override
    public NOptional<NaruRegistrationOrigin> registrationOrigin(String id) {
        ensureNotStopped();
        NaruRegistrationStore store = registrationStore();
        return store == null ? NOptional.ofEmpty() : store.origin(id);
    }

    private NaruRegistrationStore registrationStore() {
        NaruRegistrationStore store = workspace instanceof NaruWorkspaceImpl
                ? ((NaruWorkspaceImpl) workspace).getRegistrations() : null;
        if (store != null) {
            store.setDeclarationLookup(type -> NaruModelRegistrationRules.paramDeclarations(this, type));
        }
        return store;
    }

    /**
     * Materializes the registration store into the registry (design doc §11): every
     * registration becomes a provider instance addressed by its id, carrying the
     * registration's params, so its models list under {@code <id>/<model>} and every
     * config lookup is scoped to that id.
     *
     * <p>Runs at session start and after any write, replacing exactly the instances a
     * previous run added: a registration edit must reach live instances, and an id
     * used by a built-in provider is never overwritten or removed.
     */
    private void reloadRegistrations() {
        NaruRegistrationStore store = registrationStore();
        if (store == null) {
            return;
        }
        Map<String, NaruModelRegistration> regs;
        try {
            regs = store.toMap();
        } catch (RuntimeException e) {
            // a hand-edited broken entry must fail loudly where it is written, but it
            // must not prevent the session from starting with the registrations that
            // are valid
            warn(NMsg.ofC("⚠ registration store unreadable: %s", e.getMessage()));
            return;
        }
        for (String id : new ArrayList<>(registrationInstanceIds)) {
            if (!regs.containsKey(id)) {
                registry.modelProviders().remove(id.toLowerCase());
                registrationInstanceIds.remove(id);
            }
        }
        for (NaruModelRegistration reg : regs.values()) {
            String id = reg.id();
            // the registry key, which for a generic endpoint is the internal custom type — the
            // registration declares no provider, but a provider class still speaks its wire
            String endpointType = reg.endpointType();
            NaruModelProvider base = registry.provider(endpointType).orNull();
            if (base == null) {
                warn(NMsg.ofC("⚠ registration '%s' references unknown provider type '%s'",
                        id, endpointType));
                continue;
            }
            NaruModelProvider existing = registry.modelProviders().get(id.toLowerCase());
            if (existing != null && !registrationInstanceIds.contains(id)) {
                warn(NMsg.ofC("⚠ registration '%s' : id is already used by provider '%s'",
                        id, existing.name()));
                continue;
            }
            try {
                NaruModelProvider instance = base.newInstance(id);
                for (NPairElement p : reg.storedPairs()) {
                    String key = p.key().asStringValue().orNull();
                    if (key == null) {
                        continue;
                    }
                    String v = registrationParamValue(p.value());
                    if (v != null) {
                        instance.setParam(key, v);
                    }
                }
                registry.registerModelProvider(instance);
                registrationInstanceIds.add(id);
            } catch (RuntimeException e) {
                warn(NMsg.ofC("⚠ registration '%s' could not be instantiated: %s", id, e.getMessage()));
            }
        }
    }

    /**
     * A registration param as the provider param layer wants it: scalars as text,
     * arrays as comma-separated values — {@code stop} and friends are stored as
     * lists but consumed as strings.
     */
    private static String registrationParamValue(NElement e) {
        if (e == null || e.isNull()) {
            return null;
        }
        if (e.isArray()) {
            List<String> parts = new ArrayList<>();
            for (NElement c : e.asArray().map(x -> x.children()).orElse(List.of())) {
                String s = registrationParamValue(c);
                if (!NBlankable.isBlank(s)) {
                    parts.add(s);
                }
            }
            return String.join(",", parts);
        }
        if (e.isAnyStringOrName()) {
            return e.asStringValue().orNull();
        }
        if (e.isBoolean()) {
            return e.asBooleanValue().map(String::valueOf).orElse(null);
        }
        NOptional<Float> f = e.asFloatValue();
        if (f.isPresent()) {
            float v = f.get();
            if (v == Math.rint(v) && Math.abs(v) < 1.0E15) {
                return String.valueOf((long) v);
            }
            return String.valueOf(v);
        }
        return e.asStringValue().orNull();
    }

    public NOptional<NaruModelConfig> findModel(NaruModelConfig keyOrName) {
        ensureNotStopped();
        if (keyOrName == null) {
            return NOptional.ofNamedEmpty(NMsg.ofC("model"));
        }
        if (!NBlankable.isBlank(keyOrName.name())) {
            NOptional<NaruModelConfig> u = findModel(keyOrName.name());
            if (u.isPresent()) {
                return u;
            }
        }
        String p = keyOrName.provider();
        String n = keyOrName.name();
        if (NBlankable.isBlank(p)) {
            return findModel(n);
        } else if (NBlankable.isBlank(n)) {
            return NOptional.ofNamedEmpty(NMsg.ofC("model"));
        } else {
            return findModel(p + "/" + n);
        }
    }

    public NOptional<NaruModelConfig> findModel(String keyOrName) {
        ensureNotStopped();
        String ref = keyOrName == null ? null : NStringUtils.stripToNull(keyOrName);
        if (ref == null) {
            return NOptional.ofNamedEmpty(NMsg.ofC("model"));
        }
        // single provider round: modelsKeys() is network bound, never call it twice
        List<NaruModelKey> catalog = registry().modelsKeys(this);
        if (ref.contains("/")) {
            // 1. fully qualified key "provider/model"
            NOptional<NaruModelConfig> r = NaruModelKey.parse(ref).map(NaruModelConfig::new);
            if (r.isPresent() && catalog.contains(r.get().key())) {
                return NOptional.of(mergeRegistrationParams(r.get()));
            }
        } else {
            // 2. registration id (design §3): accepted bare when it pins exactly one
            //    model. A registration that pins none (or whose model is not available)
            //    resolves to nothing here — '/model use' reports its models instead of
            //    silently picking one.
            NaruRegistrationStore store = registrationStore();
            NaruModelRegistration reg = store == null ? null : store.get(ref).orNull();
            if (reg != null) {
                List<String> pins = reg.allPins();
                if (pins.size() == 1) {
                    NaruModelKey k = new NaruModelKey(ref, pins.get(0));
                    if (catalog.contains(k)) {
                        return NOptional.of(mergeRegistrationParams(new NaruModelConfig(k)));
                    }
                }
                return NOptional.ofNamedEmpty(NMsg.ofC("registration '%s'", ref));
            }
            // 3. exact model name
            for (NaruModelKey k : catalog) {
                if (k.model().equals(ref)) {
                    return NOptional.of(mergeRegistrationParams(new NaruModelConfig(k)));
                }
            }
        }
        // 4. positional index. The last '/model' listing wins because its own numbering
        //    (possibly filtered) is what the user is referring to. Only when no listing is
        //    available do we fall back to the raw catalog order.
        Integer idx = NLiteral.of(ref).asInt().orNull();
        if (idx != null) {
            int i = idx - 1;
            List<NaruModelKey> listed = listedModels;
            if (!listed.isEmpty()) {
                // the listing is authoritative: never silently fall through to another
                // row, otherwise an out-of-range index selects an unrelated model.
                if (i >= 0 && i < listed.size()) {
                    return NOptional.of(mergeRegistrationParams(new NaruModelConfig(listed.get(i))));
                }
            } else if (i >= 0 && i < catalog.size()) {
                return NOptional.of(mergeRegistrationParams(new NaruModelConfig(catalog.get(i))));
            }
        }
        return NOptional.ofNamedEmpty(NMsg.ofC("model '%s'", keyOrName));
    }

    /**
     * The registration's model-level params merged into a resolved config (design §7):
     * params are keyed by instance id, so every model selected under {@code <id>/<model>}
     * carries that registration's configuration — temperature, contextLength, stop,
     * thinkingTags, ... — rather than the base provider's.
     */
    private NaruModelConfig mergeRegistrationParams(NaruModelConfig c) {
        if (c == null) {
            return null;
        }
        NaruRegistrationStore store = registrationStore();
        NaruModelRegistration reg = store == null ? null : store.get(c.provider()).orNull();
        if (reg == null) {
            return c;
        }
        if (reg.contextLength().isPresent()) {
            c = c.withContextLength(reg.contextLength().map(Integer::longValue).orElse(c.contextLength()));
        }
        if (reg.temperature().isPresent()) {
            c = c.withTemperature(reg.temperature().orElse(c.temperature()));
        }
        if (reg.nucleusThreshold().isPresent()) {
            c = c.withNucleusThreshold(reg.nucleusThreshold().orElse(c.nucleusThreshold()));
        }
        if (reg.candidateCount().isPresent()) {
            c = c.withCandidateCount(reg.candidateCount().orElse(c.candidateCount()));
        }
        if (reg.maxTokens().isPresent()) {
            c = c.withMaxTokens(reg.maxTokens().orElse(c.maxTokens()));
        }
        if (!reg.stop().isEmpty()) {
            c = c.withStop(reg.stop());
        }
        if (reg.thinkingTags().isPresent()) {
            c = c.withThinkingTags(mergeThinkingTags(reg));
        }
        return c;
    }

    /**
     * The registration's {@code thinkingTags} in whichever shape it was written:
     * the canonical {@code {openTag, closeTag}} object (a hand-edited file), a
     * two-element array or an {@code open,close} string (both from
     * {@code --thinkingTags}). A single unpaired tag is a configuration mistake —
     * {@link NaruThinkingTags#of(String, String)} reports it instead of silently
     * pairing it with something that never matches.
     */
    private static NaruThinkingTags mergeThinkingTags(NaruModelRegistration reg) {
        NElement e = reg.thinkingTags().orNull();
        if (e == null || e.isNull()) {
            return null;
        }
        if (e.isAnyObject()) {
            return NaruThinkingTags.of(e);
        }
        List<String> p = NaruRegistrationFields.listValueOf(e);
        if (p.size() >= 2) {
            return NaruThinkingTags.of(p.get(0), p.get(1));
        }
        if (p.isEmpty()) {
            return NaruThinkingTags.of("", "");     // no tags → native-only reasoning
        }
        return NaruThinkingTags.of(p.get(0), null); // half a pair → fails loud
    }

    @Override
    public List<NaruModelKey> listedModels() {
        ensureNotStopped();
        return listedModels;
    }

    @Override
    public NaruSession setListedModels(List<NaruModelKey> models) {
        ensureNotStopped();
        this.listedModels = models == null ? Collections.emptyList() : List.copyOf(models);
        return this;
    }

    @Override
    public Instant creationInstant() {
        ensureNotStopped();
        return creationInstant;
    }

    @Override
    public Instant modificationInstant() {
        ensureNotStopped();
        return modificationInstant;
    }

    @Override
    public String uuid() {
        return uuid;
    }

    public void fireChanged() {
//        ensureNotStopped();
        this.modificationInstant = Instant.now();
        persist();
    }

    /**
     * Replaces this session's state with what the store holds for {@code uuid} in
     * {@code scope}.
     *
     * <p>Scope is passed rather than read from the field, because the scope is the answer
     * to where the state is and that is exactly what is being decided here: loading from
     * the private root and then reporting the session as public would put a private
     * conversation in a shareable folder.
     */
    private NaruSession loadFromStore(String uuid, NaruSessionScope scope) {
        ensureNotStopped();
        NaruSessionData data = store.loadData(uuid, scope).orElseThrow(
                () -> new NIllegalArgumentException(NMsg.ofC("Session '%s' not found in scope %s", uuid, scope)));
        ensureNotStopped();
        NObjectElement o = data.toElement().asObject().get();
        this.uuid = NStringUtils.firstNonBlankStripped(o.getStringValue("uuid").orElse(null), UUID.randomUUID().toString());
        adoptStoredName(o);
        this.creationInstant = NUtils.firstNonNull(o.getInstantValue("creationDate").orElse(null), Instant.now());
        this.modificationInstant = NUtils.firstNonNull(o.getInstantValue("modificationDate").orElse(null), creationInstant);
        this.storeVersion = data.version();
        // the scope the state came from is the scope the session is in; visibility is not
        // stored anywhere, because it *is* the location
        this.visibility = scope == NaruSessionScope.PUBLIC ? NaruVisibility.PUBLIC : NaruVisibility.PRIVATE;
        this.loadTimeScope = scope;
        this.resumedFromStore = true;
        this.pendingInputRequests.clear();
        NElement mv = o.get("model").orElse(null);
        this.model = mv == null || mv.isNull() ? null : new NaruModelConfig(mv);
        this.sessionDir = data.sessionDir() == null ? sessionDir : NPath.of(data.sessionDir());
        this.workingDir = data.workingDir() == null ? workingDir : NPath.of(data.workingDir());
        this.projectId = data.projectId();
        this.userName = data.user();
        this.turnOutcomes.clear();
        NElement outcomesElement = data.turnOutcomes();
        if (outcomesElement != null && outcomesElement.isAnyObject()) {
            for (var pair : outcomesElement.asObject().get().namedPairs()) {
                String key = pair.key().asStringValue().orNull();
                NaruTurnResult result = decodeTurnOutcome(pair.value());
                if (key != null && result != null) {
                    this.turnOutcomes.put(key, result);
                }
            }
        }
        env.clear();
        for (Map.Entry<String, NElement> e : data.env().entrySet()) {
            env.put(e.getKey(), NOptional.ofNullable(e.getValue()));
        }

        routines.clear();
        persistedRoutineStates.clear();
        for (String name : store.routineNames(uuid, scope)) {
            NElement r = store.loadRoutine(uuid, scope, name).orNull();
            if (r != null) {
                NaruRoutineMem rm = new NaruRoutineMem(r);
                if (rm != null) {
                    routines.put(name, rm);
                    persistedRoutineStates.put(name, r.toString());
                }
            }
        }

        tasks.clear();
        persistedTaskStates.clear();
        persistedHistories.clear();
        persistedTaskMessageIds.clear();
        NLongRef maxLong = NRef.ofLong(-1);
        for (long taskId : store.taskIds(uuid, scope)) {
            NaruTaskState state = store.loadTaskSkeleton(uuid, scope, taskId).orNull();
            if (state == null) {
                continue;
            }
            NaruTaskImpl t = new NaruTaskImpl(withHistory(state), this);
            if (state.history().isEmpty() && !state.historyIds().isEmpty()) {
                List<String> storedIds = List.copyOf(state.historyIds());
                t.setLazyHistoryLoader(() -> {
                    List<NaruMessage> loaded = store.loadHistory(uuid, scope, taskId);
                    // the very objects the task keeps, so the next checkpoint appends to them
                    PersistedHistory stored = PersistedHistory.of(loaded, storedIds);
                    if (stored != null) persistedHistories.put(taskId, stored);
                    return loaded;
                });
            }
            maxLong.set(Math.max(maxLong.get(), t.id()));
            tasks.put(t.id(), t);
            persistedTaskStates.put(t.id(), state.skeleton().toString());
            if (t.isHistoryLoaded()) {
                PersistedHistory stored = PersistedHistory.of(t.loadedHistorySnapshot(), state.historyIds());
                if (stored != null) persistedHistories.put(t.id(), stored);
            }
            persistedTaskMessageIds.put(t.id(), new LinkedHashSet<>(state.historyIds()));
            if (t.status() == NaruTaskStatus.BLOCKED_ON_INPUT) {
                NaruInputRequest request = new TaskInputRequest(t);
                pendingInputRequests.put(request.requestId(), request);
            }
        }
        // maxTaskId is the last id handed out. Starting the scan at -1 matters:
        // task id 0 is valid in persisted sessions, and the next task must be 1.
        long lastTaskId = maxLong.get();
        if (lastTaskId >= 0) maxTaskId.updateAndGet(current -> Math.max(current, lastTaskId));
        loadSessionExtensions(uuid, scope);
        return this;
    }

    /**
     * Hydrates an existing id on a newly constructed activation.
     */
    public void loadStored(String uuid, NaruSessionScope scope) {
        if (!tasks.isEmpty() || running || stopped)
            throw new IllegalStateException("loadStored requires a fresh session instance");
        loadFromStore(uuid, scope);
        this.visibility = scope == NaruSessionScope.PUBLIC ? NaruVisibility.PUBLIC : NaruVisibility.PRIVATE;
    }

    public void initializeHandleId(String uuid, NaruSessionScope scope) {
        if (!tasks.isEmpty() || running || stopped)
            throw new IllegalStateException("initializeHandleId requires a fresh session instance");
        this.uuid = Objects.requireNonNull(uuid);
        this.storeVersion = 0;
        this.loadTimeScope = scope;
        this.visibility = scope == NaruSessionScope.PUBLIC ? NaruVisibility.PUBLIC : NaruVisibility.PRIVATE;
    }

    /**
     * Puts the history back inline on a task element.
     *
     * <p>The engine works with {@link NaruMessage}s in a list; the store keeps them one
     * file per message. This is the join between the two, and it is the only place that
     * knows both shapes.
     */
    private static NElement withHistory(NaruTaskState state) {
        NObjectElementBuilder b = NObjectElementBuilder.of();
        for (NElement child : state.skeleton().asObject().get().children()) {
            if (child.isNamedPair()) {
                b.add(child.asPair().get());
            }
        }
        NArrayElementBuilder history = NArrayElementBuilder.of();
        for (NaruMessage m : state.history()) {
            history.add(m.toElement());
        }
        b.set("history", history.build());
        return b.build();
    }

    /**
     * Brings extensions up on a session that has nothing to restore, so a new session
     * reaches the same state a reloaded one does, minus the saved data.
     *
     * <p>Null state means "nothing persisted", so an extension sees exactly what it would
     * see if it had never saved anything.
     */
    private void openSessionExtensions() {
        for (NaruSessionExtension extension : registry.sessionExtensions()) {
            try {
                extension.load(this, null);
                extension.open(this);
            } catch (Exception ex) {
                // one broken extension must not cost the user the whole session
                log(NaruLogMode.SCRIPT, NMsg.ofC(
                        "session extension '%s' failed to open: %s", extension.name(), ex.getMessage()).asError());
            }
        }
    }

    /**
     * Hands each installed feature extension the state it saved. Extensions own their
     * state, so the core neither knows nor cares what is in it.
     */
    private void loadSessionExtensions(String uuid, NaruSessionScope scope) {
        persistedExtensionStates.clear();
        for (NaruSessionExtension extension : registry.sessionExtensions()) {
            try {
                NElement state = store.loadExtensionState(uuid(), scope, extension.name()).orNull();
                extension.load(this, state);
                if (state != null) persistedExtensionStates.put(extension.name(), state.toString());
                extension.open(this);
            } catch (Exception ex) {
                // one broken extension must not cost the user the whole session
                log(NaruLogMode.SCRIPT, NMsg.ofC(
                        "session extension '%s' failed to load: %s", extension.name(), ex.getMessage()).asError());
            }
        }
    }

    /**
     * Bring up one extension that was registered after this session was built.
     *
     * <p>Doing nothing else is not enough: an extension that owns durable state is only
     * correct once it has seen what it saved, and a late-registered one would otherwise
     * start from an empty state and then overwrite the stored one on the first save.
     */
    public void openSessionExtension(NaruSessionExtension extension) {
        try {
            NaruSessionScope scope = loadTimeScope == null ? scopeForNewState() : loadTimeScope;
            NElement state = store.loadExtensionState(uuid(), scope, extension.name()).orNull();
            extension.load(this, state);
            if (state != null) {
                persistedExtensionStates.put(extension.name(), state.toString());
            }
            extension.open(this);
        } catch (Exception ex) {
            // one broken extension must not cost the user the whole session
            log(NaruLogMode.SCRIPT, NMsg.ofC(
                    "session extension '%s' failed to open: %s", extension.name(), ex.getMessage()).asError());
        }
    }

    private static NaruRoutineMem loadRoutineTson(NPath x) {
        NaruRoutineMem r = null;
        try {
            r = new NaruRoutineMem(NElementReader.ofTson().ntf(false).read(x));
        } catch (Exception ex) {
            //
        }
        return r;
    }

    private static NaruRoutineMem loadRoutineText(NPath x) {
        NaruRoutineMem r = null;
        try {
            r = new NaruRoutineMem(NElementReader.ofTson().ntf(false).read(x));
        } catch (Exception ex) {
            //
        }
        return r;
    }


    @Override
    public NaruSession copy() {
        ensureNotStopped();
        this.uuid = UUID.randomUUID().toString();
        fireReloaded();
        for (NaruSessionListener listener : sessionListeners) {
            listener.onSessionReloaded(this);
        }
        return this;
    }

    @Override
    public NaruSession reset(boolean preserveIdentity) {
        ensureNotStopped();
        if (!preserveIdentity) {
            this.uuid = UUID.randomUUID().toString();
            this.name = null;
            this.nameSource = null;
            this.creationInstant = Instant.now();
            this.modificationInstant = creationInstant;
        }
        //clearHistory();
        maxTaskId.set(0);
        persist();
        fireReloaded();
        for (NaruSessionListener listener : sessionListeners) {
            listener.onSessionReloaded(this);
        }
        return this;
    }

    private <T> T stopTheWorldAndWait(NCallable<T> e) {
        NaruSchedulerImpl s = (NaruSchedulerImpl) scheduler;
        // step out of the tick this runs in (if any) before waiting on the action:
        // a worker blocked here would otherwise still be counted as ticking, and
        // hold() would wait for itself forever.
        boolean wasTicking = s.parkForStopTheWorld();
        try {
            Future<T> f = stopTheWorldAndDo(e);
            return f.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(ex);
        } catch (ExecutionException ex) {
            throw new RuntimeException(ex);
        } finally {
            s.unparkAfterStopTheWorld(wasTicking);
        }
    }

    private <T> Future<T> stopTheWorldAndDo(NCallable<T> e) {
//        ensureNotStopped();
        return ((NaruWorkspaceImpl) workspace).postAction(
                () -> {
                    if (!scheduler.isHeld()) {
                        log(NaruLogMode.SCHEDULER, NMsg.ofC("Stop the world..."));
                        scheduler.hold();
                        try {
                            return e.call();
                        } finally {
                            scheduler.resume();
                        }
                    } else {
                        return e.call();
                    }
                }
        );
    }

    @Override
    public NaruSession persist() {
        stopTheWorldAndDo(() -> {
            writeToStore(scopeForNewState());
            return null;
        });
        return this;
    }

    @Override
    public NaruSession save() {
        stopTheWorldAndWait(() -> {
            NaruSessionScope wanted = getVisibility() == NaruVisibility.PUBLIC
                    ? NaruSessionScope.PUBLIC : NaruSessionScope.PRIVATE;
            writeToStore(wanted);
            return null;
        });
        syncStore();
        return this;
    }

    /**
     * Makes what this session wrote durable ({@link NaruSessionStore#sync}). Called where a
     * turn ends: a save (so a hibernation), a task parking on input or finishing. Between
     * those points the store may defer its disk syncs.
     */
    private void syncStore() {
        try {
            NaruSessionScope scope = store.scopeOf(uuid()).orNull();
            if (scope != null) {
                store.sync(uuid(), scope);
            }
        } catch (RuntimeException e) {
            log(NaruLogMode.SCHEDULER, NMsg.ofC("could not sync session %s: %s", uuid(), e.getMessage()).asError());
        }
    }

    /**
     * Where a session's state goes, given its visibility.
     *
     * <p>Kept in one place because two callers need it and they must agree: {@link #save()}
     * writes here, and {@link #persist()} writes here too. A session that had been loaded
     * from one scope and then changed visibility writes to the new scope, so the old
     * folder is moved aside rather than left to be found by a later {@code /session list}.
     */
    private NaruSessionScope scopeForNewState() {
        return getVisibility() == NaruVisibility.PUBLIC ? NaruSessionScope.PUBLIC : NaruSessionScope.PRIVATE;
    }

    /**
     * Writes the whole session, and moves it to the requested scope if it is not there.
     *
     * <p>Order matters. State is written into the current scope first, because that folder
     * exists and is known good; only then is it moved. Moving first would mean writing into
     * a directory the store had not yet been told about, and a crash between the two would
     * leave the session in a scope the user asked to leave.
     */
    private void writeToStore(NaruSessionScope scope) {
        NaruSessionScope current = store.scopeOf(uuid()).orElse(null);
        if (current == scope) {
            writeStateInPlace(scope);
        } else {
            writeStateInPlace(current == null ? scope : current);
            if (current != null) {
                store.move(uuid(), current, scope);
            }
            this.loadTimeScope = scope;
        }
    }

    private synchronized void writeStateInPlace(NaruSessionScope scope) {
        if (!store.exists(uuid(), scope)) {
            if (!store.createIfAbsent(sessionData(), scope)) {
                long actual = store.loadData(uuid(), scope).map(NaruSessionData::version).orElse(-1L);
                throw new NaruSessionConflictException(uuid(), storeVersion, actual);
            }
            storeVersion = 0;
        } else {
            storeVersion = store.compareAndSetData(sessionData(), scope, storeVersion);
        }
        for (NaruTask t : tasks.values()) {
            NaruTaskImpl impl = (NaruTaskImpl) t;
            NElement skeleton = impl.toSkeletonElement();
            String skeletonHash = skeleton.toString();
            if (!impl.isHistoryLoaded()) {
                if (!skeletonHash.equals(persistedTaskStates.get(t.id()))) {
                    NaruTaskState state = NaruTaskState.of(t.id(), skeleton,
                            new ArrayList<>(persistedTaskMessageIds.getOrDefault(t.id(), Set.of())), List.of());
                    // Preserve store position order rather than the set iteration order.
                    NaruTaskState old = store.loadTaskSkeleton(uuid(), scope, t.id()).orNull();
                    if (old != null) state = NaruTaskState.of(t.id(), skeleton, old.historyIds(), List.of());
                    store.saveTaskSkeleton(uuid(), scope, state);
                    persistedTaskStates.put(t.id(), skeletonHash);
                }
                continue;
            }
            persistLoadedTask(impl, scope, skeleton, skeletonHash, () -> {
            });
        }
        for (Map.Entry<String, NaruRoutine> e : routines.entrySet()) {
            NElement state = e.getValue().toElement();
            String hash = state.toString();
            if (!hash.equals(persistedRoutineStates.get(e.getKey()))) {
                store.saveRoutine(uuid(), scope, e.getKey(), state);
                persistedRoutineStates.put(e.getKey(), hash);
            }
        }
        saveSessionExtensions(scope);
    }

    /**
     * This session's metadata as the store's own value type.
     */
    private NaruSessionData sessionData() {
        Map<String, NElement> values = new LinkedHashMap<>();
        for (Map.Entry<String, NOptional<NElement>> e : env.entrySet()) {
            values.put(e.getKey(), e.getValue().orNull());
        }
        return new NaruSessionData()
                .uuid(uuid())
                .name(name())
                .nameSource(nameSource)
                .creationInstant(creationInstant)
                .modificationInstant(modificationInstant)
                .model(model == null ? null : model.toElement())
                .sessionDir(sessionDir.toString())
                .workingDir(workingDir == null ? null : workingDir.toString())
                .projectId(projectId)
                .user(userName)
                .version(storeVersion)
                .turnOutcomes(encodeTurnOutcomes(turnOutcomes))
                .env(values);
    }

    /**
     * Asks each installed feature extension to persist its state.
     *
     * <p>This runs on every {@link #persist()}, not only on a user-initiated save, so
     * extension save hooks are expected to be cheap and idempotent.
     */
    private void saveSessionExtensions(NaruSessionScope scope) {
        for (NaruSessionExtension extension : registry.sessionExtensions()) {
            try {
                NElement state = extension.save(this);
                if (state == null) {
                    // an extension with nothing to persist must not leave a stale record
                    // behind, or a later load would resurrect discarded state
                    if (persistedExtensionStates.remove(extension.name()) != null) {
                        store.deleteExtensionState(uuid(), scope, extension.name());
                    }
                } else {
                    String hash = state.toString();
                    if (!hash.equals(persistedExtensionStates.get(extension.name()))) {
                        store.saveExtensionState(uuid(), scope, extension.name(), state);
                        persistedExtensionStates.put(extension.name(), hash);
                    }
                }
            } catch (Exception ex) {
                // failing to persist one extension must not fail the whole session save
                log(NaruLogMode.SCRIPT, NMsg.ofC(
                        "session extension '%s' failed to save: %s", extension.name(), ex.getMessage()).asError());
            }
        }
    }

    public NaruSession load(String otherUuid) {
        stopTheWorldAndWait(() -> {
            NaruSessionScope scope = store.scopeOf(otherUuid).orElseThrow(
                    () -> new NIllegalArgumentException(NMsg.ofC("Session '%s' not found", otherUuid)));
            loadFromStore(otherUuid, scope);
            setVisibility(scope == NaruSessionScope.PUBLIC ? NaruVisibility.PUBLIC : NaruVisibility.PRIVATE);
            ((NaruSchedulerImpl) scheduler).reloadState();
            return this;
        });
        fireReloaded();
        for (NaruSessionListener listener : sessionListeners) {
            listener.onSessionReloaded(this);
        }
        return this;
    }


//    @Override
//    public NaruSession reload() {
//        stopTheWorldAndWait(() -> {
//            // The scope to reload from is the one this session was last loaded from or
//            // written to. Looking in "both, private first" instead would make a session
//            // that was deliberately made public silently come back private if a stale
//            // private folder survived a move.
//            NaruSessionScope scope = loadTimeScope != null ? loadTimeScope : scopeForNewState();
//            if (store.exists(uuid(), scope)) {
//                loadFromStore(uuid(), scope);
//                setVisibility(scope == NaruSessionScope.PUBLIC ? NaruVisibility.PUBLIC : NaruVisibility.PRIVATE);
//            } else {
//                // nothing stored under this uuid: this session has never been saved, so
//                // it is a new session rather than a broken one
//                this.uuid = UUID.randomUUID().toString();
//                this._prepareInit();
//            }
//            ((NaruSchedulerImpl) scheduler).reloadState();
//            return null;
//        });
//        fireReloaded();
//        for (NaruSessionListener listener : sessionListeners) {
//            listener.onSessionReloaded(this);
//        }
//        return this;
//    }

    @Override
    public NaruSession restoreFromStore() {
        Boolean b = stopTheWorldAndWait(() -> {
            NaruSessionScope scope = loadTimeScope != null ? loadTimeScope : scopeForNewState();
            if (store.exists(uuid(), scope)) {
                loadFromStore(uuid(), scope);
                setVisibility(scope == NaruSessionScope.PUBLIC ? NaruVisibility.PUBLIC : NaruVisibility.PRIVATE);
                ((NaruSchedulerImpl) scheduler).reloadState();
                return true;
            }
            return false;
        });
        if (b) {
            fireReloaded();
            for (NaruSessionListener listener : sessionListeners) {
                listener.onSessionReloaded(this);
            }
        }
        return this;
    }

    /**
     * Tells the owning agent this session's state was reloaded. A session built without an
     * agent listener is legitimate (tests embed one directly), so the callback is optional.
     */
    private void fireReloaded() {
        if (sessionListener != null) {
            sessionListener.onSessionReloaded(this);
        }
    }

    private void _prepareInit() {
        this.name = null;
        this.nameSource = null;
        this.creationInstant = Instant.now();
        this.modificationInstant = creationInstant;
        this.maxTaskId.set(0);
        this.loadTimeScope = null;
    }

    @Override
    public NElement toElement() {
        NObjectElementBuilder o = NObjectElementBuilder.of();
        o.set("uuid", uuid());
        o.set("name", name());
        o.set("nameSource", NElement.ofString(nameSource().name()));
        o.set("creationDate", NElement.ofInstant(creationInstant));
        o.set("modificationDate", NElement.ofInstant(modificationInstant));
        o.set("model", model == null ? null : model.toElement());
        o.set("sessionDir", NElement.ofString(sessionDir.toString()));
        o.set("workingDir", workingDir == null ? null : NElement.ofString(workingDir.toString()));
        if (projectId != null) {
            o.set("projectId", NElement.ofString(projectId));
        }
        if (userName != null) {
            o.set("user", NElement.ofString(userName));
        }
        NObjectElementBuilder _props = NObjectElementBuilder.of();
        for (Map.Entry<String, NOptional<NElement>> e : env.entrySet()) {
            _props.add(e.getKey(), NElement.of(e.getValue().orNull()));
        }
        o.set("env", _props.build());
        return o.build();
    }

    /**
     * Pushes a line of user input into the session. This is how a headless host answers a
     * question: it hands the text over whenever it arrives, from any thread, and the task
     * that asked resumes.
     */
    @Override
    public void deliverInput(String line) {
        deliverInput(line, List.of());
    }

    @Override
    public void deliverInput(String line, List<String> images) {
        ensureNotStopped();
        NaruTask fg = findTask(foregroundTaskId).orNull();
        if (fg == null) {
            handleSessionCommand(line);
            return;
        }
        if (fg.status() == NaruTaskStatus.BLOCKED_ON_INPUT) {
            ((NaruTaskSchedulerView) fg).deliverInput(line, images);// store in task
            ((NaruSchedulerImpl) scheduler).ready(fg.id());
        }
    }

    /**
     * Called by the scheduler when a task becomes BLOCKED_ON_INPUT. The question is handed
     * to the interaction, which decides whether that means blocking a terminal thread or
     * pushing it to a browser.
     */
    public void onInputRequested(NaruTask task) {
        ensureNotStopped();
        String requestId = Long.toString(task.id());
        if (pendingInputRequests.containsKey(requestId)) {
            return; // already published when the task parked; scheduler requeue is idempotent
        }
        NaruInputRequest request = new TaskInputRequest(task);
        if (pendingInputRequests.putIfAbsent(request.requestId(), request) != null) {
            return;
        }
        interaction.requestInput(request);
    }

    /**
     * One outstanding question, as seen by the interaction.
     * <p>
     * Guarded so the first answer wins. Without it, a browser that reconnects and replays
     * a submission would resume the same task twice, and the two runs would interleave
     * their statements into one history.
     */
    private final class TaskInputRequest implements NaruInputRequest {
        private final NaruTask task;
        private final AtomicBoolean answered = new AtomicBoolean();

        TaskInputRequest(NaruTask task) {
            this.task = task;
        }

        @Override
        public NMsg prompt() {
            return ((NaruTaskSchedulerView) task).pendingPrompt();
        }

        @Override
        public NaruTask task() {
            return task;
        }

        @Override
        public String requestId() {
            return Long.toString(task.id());
        }

        @Override
        public void deliver(String line) {
            deliver(line, (String) null);
        }

        @Override
        public void deliver(String line, String idempotencyKey) {
            deliver(line, List.of(), idempotencyKey);
        }

        @Override
        public void deliver(String line, List<String> images, String idempotencyKey) {
            if (!answered.compareAndSet(false, true)) {
                return;
            }
            if (stopped) {
                return;
            }
            if (idempotencyKey != null && task instanceof NaruTaskImpl impl && !impl.claimInputKey(idempotencyKey))
                return;
            pendingInputRequests.remove(requestId(), this);
            ((NaruTaskSchedulerView) task).deliverInput(line, images);
            ((NaruTaskSchedulerView) task).status(NaruTaskStatus.READY);
            ((NaruSchedulerImpl) scheduler).enqueue(task);
        }

        @Override
        public void cancel(String reason) {
            if (!answered.compareAndSet(false, true)) {
                return;
            }
            if (stopped) {
                return;
            }
            pendingInputRequests.remove(requestId(), this);
            // Nobody is going to answer, so the task must not stay blocked forever.
            log(NaruLogMode.SCRIPT, NMsg.ofC("input cancelled: %s", reason));
            try {
                // publish the reason before the transition: the task is about to deregister
                // itself, and error() is the only place left that can say why it failed. Without
                // this a FAILED task reports no reason at all, because the cancellation is the
                // engine's doing and no statement ever wrote it.
                task.setTaskEnv("lastError", NElement.of(reason));
                ((NaruTaskSchedulerView) task).status(NaruTaskStatus.FAILED);
            } catch (Exception ignored) {
                // a task that refuses to change state is already terminal
            }
        }
    }

    @Override
    public List<NaruPendingInput> pendingInputs() {
        List<NaruPendingInput> out = new ArrayList<>();
        for (NaruInputRequest request : pendingInputRequests.values()) {
            out.add(new NaruPendingInput(request.task().id(), request.requestId(),
                    request.prompt() == null ? "" : request.prompt().toString()));
        }
        out.sort(java.util.Comparator.comparingLong(NaruPendingInput::taskId));
        return out;
    }

    @Override
    public boolean deliverPendingInput(String requestId, String text) {
        return deliverPendingInput(requestId, text, null);
    }

    public boolean hasDeliveredInputKey(String key) {
        if (key == null) return false;
        for (NaruTask task : tasks.values()) {
            if (task instanceof NaruTaskImpl impl && impl.hasInputKey(key)) return true;
        }
        NaruSessionScope scope = loadTimeScope == null ? scopeForNewState() : loadTimeScope;
        for (long taskId : store.taskIds(uuid(), scope)) {
            NaruTaskState state = store.loadTaskSkeleton(uuid(), scope, taskId).orNull();
            if (state == null) continue;
            NElement keys = state.skeleton().asObject().get().get("deliveredInputKeys").orNull();
            if (keys != null && keys.isAnyArray()) {
                for (NElement storedKey : keys.asArray().get()) {
                    if (key.equals(storedKey.asStringValue().orNull())) return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean deliverPendingInput(String requestId, String text, String idempotencyKey) {
        return deliverPendingInput(requestId, text, List.of(), idempotencyKey);
    }

    @Override
    public boolean deliverPendingInput(String requestId, String text,
                                       List<String> images, String idempotencyKey) {
        NaruInputRequest request = pendingInputRequests.get(requestId);
        if (request == null) return false;
        request.deliver(text, images, idempotencyKey);
        return true;
    }

    @Override
    public boolean isHibernateEligible() {
        List<NaruTask> live = tasks.values().stream().filter(t -> !t.status().isCompleted()).collect(Collectors.toList());
        if (live.isEmpty()) return false;
        for (NaruTask task : live) {
            if (task.status() != NaruTaskStatus.BLOCKED_ON_INPUT) return false;
        }
        for (NaruToolset toolset : registry.toolsets()) {
            if (toolset.hibernationPolicy() == NaruHibernationPolicy.PINS && toolset.hasLiveResource(this))
                return false;
        }
        for (NaruTool tool : registry.tools().values()) {
            if (tool.hibernationPolicy() == NaruHibernationPolicy.PINS && tool.hasLiveResource(this)) return false;
        }
        return true;
    }

    @Override
    public boolean hasLiveTasks() {
        return tasks.values().stream().anyMatch(t -> !t.status().isCompleted());
    }

    public void hibernate() {
        if (!tryHibernate()) throw new IllegalStateException("session is not quiescent on input");
    }

    /**
     * {@link #hibernate()}, declining instead of throwing when the session is not quiescent.
     * <p>
     * A host deciding to hibernate reads the session first, and a task can wake between that
     * read and this call (its status is written before its listeners run, so not even a change
     * count sees it yet). Such a host wants to back off and look again, not fail a turn.
     *
     * @return {@code false}, with nothing done, when a task is not parked on input
     */
    public boolean tryHibernate() {
        // Never hold this session's monitor across save(): the save is posted to the workspace
        // maintenance thread, and that thread takes this very monitor to write the state
        // (writeStateInPlace), as does a worker mid-way through its tick (checkpointTask).
        // Holding it here meant the writer waited for this caller while this caller waited for
        // the writer — hibernate() never returned. That is how closing an idle window froze the
        // whole desktop: the close path sat inside this method on the EDT and never reached its
        // exit. Eligibility still decides first; only the teardown below takes the monitor.
        if (!isHibernateEligible()) return false;
        save();
        synchronized (this) {
            if (stopped || stopping) {
                // stop() got here first (it needs no monitor of its own); its teardown is the one
                // that stands, and repeating the teardown below would close every toolset twice
                return true;
            }
            for (NaruToolset toolset : registry.toolsets()) toolset.onHibernate(this);
            for (NaruTool tool : registry.tools().values()) tool.onHibernate(this);
            interaction.onHibernate();
            registry.closeToolsets();
            // Toolsets with restartable resources release them in onHibernate; clearing the
            // open marker lets the next activation lazily reopen them when tools are resolved.
            stopped = true;
            running = false;
            scheduler.shutdown();
            interaction.close();
        }
        return true;
    }

    /**
     * A line arrived with no foreground task to take it.
     *
     * <p>The terminal never comes here: its readline thread parks a task on input before a human
     * can type, so there is always a foreground. A headless host has no reader thread, which means
     * "no foreground" is the ordinary state at the start of a session rather than an error — and
     * until now the line was dropped on the floor, silently, which is the one thing §1 lists as a
     * reason the REPL needs a better front end at all.
     *
     * <p>So the line is treated as the line a readline would have returned: the same parser, the
     * same task mode, the same task. A {@code /directive} runs as a directive, prose becomes a model
     * call, and because the task is INTERACTIVE it parks on its own readline when the turn ends —
     * which is what gives the <em>next</em> line a foreground to land on. Making that task the
     * foreground is deliberate: {@link #run(NaruTaskSpec)} refuses to hijack it because a spawned
     * run has a host already talking to something, and here nothing is.
     *
     * <p>A line that does not parse leaves the task behind and running, not killed. The engine has
     * already logged why, an interactive task with nothing to do parks on input rather than
     * terminating, and terminating it would be the worse bug: a task reaching a terminal state is
     * deregistered, and the last task leaving the session stops it. Dropping a typo would take the
     * session down with it.
     */
    private void handleSessionCommand(String line) {
        ensureNotStopped();
        if (line == null || line.isBlank()) {
            return;
        }
        NaruTask task = newTask(NaruTaskSpec.of().name("session"));
        try {
            task.taskMode(NaruTaskMode.INTERACTIVE);
            // parseStatement logs its own failure — an unknown directive says so and returns empty
            // — so there is no second error message to write here.
            NaruStatement statement = task.parseStatement(line).orNull();
            if (statement != null) {
                task.addStatement(statement);
            }
        } finally {
            // released even when the parser throws, so the task parks on readline instead of
            // sitting held forever, which would make the session unhibernable
            task.fg().unhold();
        }
    }

    @Override
    public void log(NaruLogMode mode, NMsg s) {
        if (mode == NaruLogMode.SCHEDULER && !isTrace()) {
            return;
        }
        interaction.write(mode, s);
    }

    @Override
    public void logStream(NaruLogMode mode, NMsg fragment, boolean end) {
        if (mode == NaruLogMode.SCHEDULER && !isTrace()) {
            return;
        }
        interaction.writeStream(mode, fragment, end);
    }

    @Override
    public void log(NaruLogMode mode, NMsg s, long taskId) {
        if (mode == NaruLogMode.SCHEDULER && !isTrace()) {
            return;
        }
        interaction.write(mode, s, taskId);
    }

    @Override
    public void logStream(NaruLogMode mode, NMsg fragment, boolean end, long taskId) {
        if (mode == NaruLogMode.SCHEDULER && !isTrace()) {
            return;
        }
        interaction.writeStream(mode, fragment, end, taskId);
    }

    /**
     * A problem the user needs to know about but that is not a statement to execute.
     * <p>
     * Routed through the session's own interaction rather than the process stdout: with
     * several sessions running, output written straight to the console cannot be traced
     * back to the session that produced it.
     */
    void warn(NMsg message) {
        interaction.write(NaruLogMode.SCRIPT, message);
    }

    /**
     * Forwards a tool-call lifecycle report to the interaction being watched.
     * <p>
     * Guarded, unlike {@link #log}: the tool has already run and its result is already in the
     * model's history by the time this fires, so a host that cannot draw a card must not be
     * able to fail the turn that was reporting to it.
     */
    @Override
    public void reportToolCall(net.thevpc.naru.api.agent.NaruToolCallEvent event) {
        try {
            interaction.reportToolCall(event);
        } catch (Throwable error) {
            log(NaruLogMode.SCHEDULER, NMsg.ofC("[%s] tool-call listener failed on %s: %s",
                    error, event, event.toolName()));
        }
    }

    private boolean isTrace() {
        return getSessionEnv("trace").map(x -> NLiteral.of(x).asBoolean().orNull()).orElse(false);
    }


    public void _reportUsing(NPath source) {
        if (alreadyLoadedFiles.add(source)) {
            log(NaruLogMode.AGENT_RESPONSE, NMsg.ofC("Loading agent from %s", source));
        }
    }

    public List<NPath> listOverridablePaths(NPath publicPath, NPath privatePath, Predicate<String> nameFilter) {
        ensureNotStopped();
        Map<String, NPath> publicFiles = publicPath.list().stream().filter(x -> x.isRegularFile() && nameFilter.test(x.name())).collect(Collectors.toMap(x -> x.name(), x -> x));
        Map<String, NPath> privateFiles = privatePath.list().stream().filter(x -> x.isRegularFile() && nameFilter.test(x.name())).collect(Collectors.toMap(x -> x.name(), x -> x));
        Map<String, NPath> all = new HashMap<>();
        all.putAll(publicFiles);
        all.putAll(privateFiles);
        return all.values().stream().sorted(Comparator.comparing(NPath::name)).collect(Collectors.toList());
    }

    private List<NaruMessage> loadAgentClassPath(String[] agentFileNames) {
        ensureNotStopped();
        Set<ClassLoader> classLoaders = new LinkedHashSet<>(Arrays.asList(
                getClass().getClassLoader(),
                Thread.currentThread().getContextClassLoader()
        ));
        StringBuilder sb = new StringBuilder();
        Set<String> validNames = new TreeSet<>();
        for (String agentFileName : agentFileNames) {
            String r = "META-INF/naru/agents/" + agentFileName;
            for (ClassLoader classLoader : classLoaders) {
                URL u = classLoader.getResource(r);
                if (u != null) {
                    byte[] b = NIOUtils.readBytes(u);
                    if (b.length > 0) {
                        if (alreadyLoadedFiles.add(NPath.of(u))) {
                            log(NaruLogMode.AGENT_RESPONSE, NMsg.ofC("Loading agent from %s", NPath.of(u)));
                        }
                        String content = new String(b, StandardCharsets.UTF_8).trim();
                        if (!NBlankable.isBlank(content)) {
                            if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') {
                                sb.append("\n");
                            }
                            validNames.add(u.toString());
                            sb.append(content);
                        }
                    }
                }
            }
        }
        if (sb.toString().trim().length() > 0) {
            return Collections.singletonList(NaruMessage.user(
                    "### AGENT CLASSPATH:\n" + sb
            ).setSource(NaruSource.CLASSPATH).setSourceName(validNames.size() == 1 ? validNames.stream().findFirst().get() : validNames.toString()));
        }
        return new ArrayList<>();
    }


    public NPath workingDir() {
        ensureNotStopped();
        return workingDir;
    }

    public NaruSession workingDir(NPath workingDir) {
        ensureNotStopped();
        NPath nf = workingDir.toAbsolute(this.workingDir);
        if (!nf.equals(this.workingDir)) {
            this.workingDir = nf;
            fireChanged();
        }
        return this;
    }

    @Override
    public String projectId() {
        ensureNotStopped();
        return projectId;
    }

    @Override
    public NaruSession projectId(String projectId) {
        ensureNotStopped();
        String value = projectId == null || projectId.trim().isEmpty() ? null : projectId.trim();
        if (!Objects.equals(value, this.projectId)) {
            this.projectId = value;
            fireChanged();
        }
        return this;
    }

    @Override
    public String userName() {
        ensureNotStopped();
        return userName;
    }

    @Override
    public NaruSession user(String user) {
        ensureNotStopped();
        String value = user == null || user.trim().isEmpty() ? null : user.trim();
        if (!Objects.equals(value, this.userName)) {
            this.userName = value;
            fireChanged();
        }
        return this;
    }

    /** Plain assignment for the builder's seed-before-start path: no change event, no persist. */
    void _setProjectId(String projectId) {
        this.projectId = projectId == null || projectId.trim().isEmpty() ? null : projectId.trim();
    }

    /** Plain assignment for the builder's seed-before-start path: no change event, no persist. */
    void _setUserName(String user) {
        this.userName = user == null || user.trim().isEmpty() ? null : user.trim();
    }


    /**
     * The store configuration for this project.
     *
     * <p>The store directory is anchored at the <b>workspace's</b> project directory, not
     * at this session's session directory: the session directory is the directory the
     * session is anchored <em>to</em> (skills, configuration), while session storage is
     * the workspace's own flat catalog — sessions of several project folders live in one
     * store and a project move never moves a directory. Falling back to the session
     * directory is only the pre-workspace shape, kept for a workspace without a stated
     * project directory. Scope comes from project configuration, which is the only place
     * a default belongs — the brief calls for private, and a project that wants its
     * sessions shared says so in one line.
     */
    private NaruStoreConfig storeConfig() {
        return NaruStoreConfigs.forProject(storeAnchor(), workspace.env());
    }

    /**
     * The directory whose {@code .naru} holds this session's storage: the workspace's
     * project directory when it has one, else this session's own directory.
     */
    NPath storeAnchor() {
        NPath root = workspace.projectDirectory();
        return root != null ? root : sessionDir;
    }

    /**
     * The configured store name, or null for the default implementation.
     *
     * <p>Read from the session's own environment rather than from a field, because it
     * decides where this very object will write and so cannot be read back out of one.
     * The system property is the escape hatch for a one-off run against a different
     * backend, which is exactly the case a config file is the wrong tool for.
     */
    private String storeName() {
        return NaruStoreConfigs.storeName(workspace.env());
    }

    @Override
    public NPath sessionDir() {
        ensureNotStopped();
        return sessionDir;
    }

    /**
     * Changes the project root (WP7). Every live task follows the new root, each feature is
     * told through {@link NaruSessionExtension#onSessionDirChanged} so it can re-resolve what
     * is rooted at the session directory (skill roots, for one), and {@code sessiondir-change} is fired.
     * <p>
     * Per-task selections and granted tag sets are deliberately untouched: only
     * <em>availability</em> is re-resolved, so a loaded skill that disappeared at the new
     * root is reported by the feature's own doctor instead of being silently dropped.
     * <p>
     * Storage is not migrated: this session keeps writing to the store it was created with
     * (O9). Running the workspace init is the caller's job -- {@code /sessiondir} calls
     * {@link NaruTask#runInitHooks} once after this returns.
     */
    @Override
    public NaruSession sessionDir(NPath sessionDir) {
        ensureNotStopped();
        NPath nf = sessionDir.toAbsolute(this.sessionDir).normalize();
        NPath old = this.sessionDir;
        if (!nf.equals(old)) {
            this.sessionDir = nf;
            // live tasks follow the root; the setSessionDir setter fires their change too,
            // so each task's sessionDir() answer stays consistent between this call and
            // the next tick
            for (NaruTask t : tasks.values()) {
                t.setSessionDir(nf);
            }
            for (NaruSessionExtension extension : registry.sessionExtensions()) {
                try {
                    extension.onSessionDirChanged(this, old, nf);
                } catch (Exception e) {
                    // one broken feature must not break the navigation
                    log(NaruLogMode.SCRIPT, NMsg.ofC(
                            "session extension '%s' failed on project change: %s",
                            extension.name(), e).asError());
                }
            }
            Map<String, NElement> payload = new LinkedHashMap<>();
            payload.put("oldSessionDir", NElement.ofString(old == null ? null : old.toString()));
            payload.put("newSessionDir", NElement.ofString(nf.toString()));
            fireEvent(NaruEvent.SESSION_DIR_CHANGE, payload);
            fireChanged();
        }
        return this;
    }

    /**
     * Appends a session-scoped event with no task as its source. Used for
     * {@link NaruEvent#SESSION_START} and {@link NaruEvent#SESSION_DIR_CHANGE}, which are
     * notifications about the session itself rather than about a task.
     */
    @Override
    public NaruSession fireEvent(String eventName, Map<String, NElement> payload) {
        eventLog.append(new NaruEvent(
                eventName,
                payload == null ? new LinkedHashMap<>() : payload,
                -1L, -1L, Instant.now(),
                NaruEventTargets.ofEveryone(),
                NaruRetentionPolicies.ofDefault()));
        return this;
    }

    /**
     * The deprecated init-on-cd flag. Read once (a system property wins, then the session
     * environment, then the project configuration) and cached: the value is a migration
     * switch, not something that should be re-read mid-session.
     */
    public boolean isInitOnCdEnabled() {
        if (initOnCdEnabled == null) {
            initOnCdEnabled = resolveInitOnCd();
        }
        return initOnCdEnabled;
    }

    private boolean resolveInitOnCd() {
        String[] keys = {"naru.hooks.initOnCd", "naru.initOnCd", "session.initOnCd", "init.onCd"};
        String sys = System.getProperty("naru.hooks.initOnCd");
        if (sys == null || sys.trim().isEmpty()) {
            sys = System.getProperty("naru.initOnCd");
        }
        if (sys != null && !sys.trim().isEmpty()) {
            return NLiteral.of(sys.trim()).asBoolean().orElse(false);
        }
        for (String key : keys) {
            Boolean b = getSessionEnv(key).map(x -> NLiteral.of(x).asBoolean().orNull()).orNull();
            if (b != null) {
                return b;
            }
        }
        for (String key : keys) {
            Boolean b = getProjectEnv(key).map(x -> NLiteral.of(x).asBoolean().orNull()).orNull();
            if (b != null) {
                return b;
            }
        }
        return false;
    }

    /**
     * One warning per session, on the first {@code /cd} that would have run hooks under the
     * old behaviour. Repeating it on every navigation would bury it.
     */
    public void warnInitOnCdDeprecated() {
        if (!initOnCdWarned) {
            initOnCdWarned = true;
            warn(NMsg.ofC("⚠ init-on-cd is deprecated: '/cd' no longer runs "
                    + ".naru/hooks/init.naru. Use '/sessiondir <dir>' to switch project (it runs "
                    + "the workspace init once), or set naru.initOnCd=true to keep the old "
                    + "behaviour temporarily."));
        }
    }

    /**
     * The effect-tag matching mode (O3). {@code write}, {@code exec} and {@code network}
     * are effect tags; under the AND rule a tool is visible only when <em>every</em> effect
     * tag it wears is granted (domain tags keep their OR behaviour). Off by default: the
     * flag exists so the change can be evaluated before it becomes the rule.
     * <p>
     * Read once (a system property wins, then the session environment, then the project
     * configuration) and cached.
     *
     * @return {@code "on"}, {@code "warn"} or {@code "off"}
     */
    public String effectTagAndMode() {
        if (effectTagAndMode == null) {
            effectTagAndMode = resolveEffectTagAnd();
        }
        return effectTagAndMode;
    }

    /**
     * Whether the effect-tag AND rule is enforced (O3).
     */
    public boolean isEffectTagAndEnabled() {
        return "on".equals(effectTagAndMode());
    }

    /**
     * Whether a grant that would be insufficient under the AND rule is reported (O3).
     */
    public boolean isEffectTagAndWarn() {
        return "warn".equals(effectTagAndMode());
    }

    private String resolveEffectTagAnd() {
        String[] keys = {"naru.tags.effectAnd", "session.tags.effectAnd", "tags.effectAnd"};
        String sys = System.getProperty("naru.tags.effectAnd");
        String raw = sys;
        if (raw == null || raw.trim().isEmpty()) {
            for (String key : keys) {
                NElement v = getSessionEnv(key).orNull();
                if (v != null) {
                    raw = NaruTaskConfig.toText(v);
                    break;
                }
            }
        }
        if (raw == null || raw.trim().isEmpty()) {
            for (String key : keys) {
                NElement v = getProjectEnv(key).orNull();
                if (v != null) {
                    raw = NaruTaskConfig.toText(v);
                    break;
                }
            }
        }
        String s = raw == null ? "" : raw.trim().toLowerCase();
        return switch (s) {
            case "on", "true", "yes", "1", "and", "enforce" -> "on";
            case "warn", "warning", "warn-only" -> "warn";
            default -> "off";
        };
    }

    /**
     * Reports, once per session, the tools whose visibility OR grants but the effect-tag
     * AND rule would withdraw. Migration aid for O3: the grant set stays sufficient today,
     * and the warning says exactly which tools would disappear if the flag were turned on.
     */
    public void warnEffectTagAnd(java.util.Collection<String> tools) {
        if (effectTagAndWarned || tools == null || tools.isEmpty()) {
            return;
        }
        effectTagAndWarned = true;
        java.util.List<String> sorted = new java.util.ArrayList<>(tools);
        java.util.Collections.sort(sorted);
        warn(NMsg.ofC("⚠ effect-tag AND rule (O3, warning mode): these visible tools would "
                        + "need every effect tag (write/exec/network) granted, not just one: %s. "
                        + "Grant the missing effects or leave naru.tags.effectAnd off.",
                String.join(", ", sorted)));
    }

    @Override
    public NaruSession terminate() {
        // Idempotent, like stop(): terminating an already stopped/terminated session
        // is a no-op instead of throwing (ensureNotStopped would throw).
        if (stopped) {
            return this;
        }
        for (Map.Entry<Long, NaruTask> e : new HashMap<>(tasks).entrySet()) {
            e.getValue().kill();
        }
        return this;
    }

    public boolean hasMoreStatements() {
        ensureNotStopped();
        for (Map.Entry<Long, NaruTask> e : new HashMap<>(tasks).entrySet()) {
            if (e.getValue().hasMoreStatements()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public NaruWorkspace agent() {
        ensureNotStopped();
        return workspace;
    }

    @Override
    public NaruSessionStoreManager sessionStoreManager() {
        ensureNotStopped();
        return sessionStoreManager;
    }

    /**
     * The raw store this session is bound to.
     *
     * <p>Package-visible on purpose: it exists so {@link NaruSessionStoreManagerImpl} can
     * read and update <em>other</em> saved sessions' metadata without going through a live
     * session object. The public seam for catalog operations is
     * {@link #sessionStoreManager()}.
     */
    NaruSessionStore rawSessionStore() {
        return store;
    }

    /** Record the original outcome of an idempotent turn (persisted with session metadata). */
    public void recordTurnOutcome(String key, NaruTurnResult result) {
        if (key == null || result == null) return;
        turnOutcomes.put(key, result);
    }

    /** The original outcome previously recorded for an input key, or null. */
    public NaruTurnResult turnOutcome(String key) {
        return key == null ? null : turnOutcomes.get(key);
    }

    private static NElement encodeTurnOutcomes(Map<String, NaruTurnResult> outcomes) {
        if (outcomes == null || outcomes.isEmpty()) return null;
        NObjectElementBuilder root = NObjectElementBuilder.of();
        for (Map.Entry<String, NaruTurnResult> e : outcomes.entrySet()) {
            root.set(e.getKey(), encodeTurnOutcome(e.getValue()));
        }
        return root.build();
    }

    private static NElement encodeTurnOutcome(NaruTurnResult result) {
        NObjectElementBuilder o = NObjectElementBuilder.of()
                .set("status", result.status() == null ? NaruTurnStatus.FAILED.name() : result.status().name())
                .set("lagged", result.lagged());
        NArrayElementBuilder pending = NElement.ofArrayBuilder();
        for (NaruPendingInput p : result.pendingInputs()) {
            pending.add(p.toElement());
        }
        o.set("pendingInputs", pending.build());
        if (result.failure() != null) {
            Throwable f = result.failure();
            o.set("failureType", f.getClass().getName());
            o.set("failureMessage", f.getMessage() == null ? String.valueOf(f) : f.getMessage());
        }
        return o.build();
    }

    private static NaruTurnResult decodeTurnOutcome(NElement element) {
        if (element == null || !element.isAnyObject()) return null;
        NObjectElement o = element.asObject().get();
        String statusName = o.getStringValue("status").orNull();
        NaruTurnStatus status;
        try {
            status = statusName == null ? NaruTurnStatus.FAILED : NaruTurnStatus.valueOf(statusName);
        } catch (RuntimeException e) {
            status = NaruTurnStatus.FAILED;
        }
        boolean lagged = o.getBooleanValue("lagged").orElse(false);
        List<NaruPendingInput> pending = new ArrayList<>();
        NElement pArr = o.get("pendingInputs").orNull();
        if (pArr != null && pArr.isAnyArray()) {
            for (NElement item : pArr.asArray().get()) {
                NaruPendingInput p = NaruPendingInput.of(item).orNull();
                if (p != null) pending.add(p);
            }
        }
        Throwable failure = null;
        String msg = o.getStringValue("failureMessage").orNull();
        if (msg != null || status == NaruTurnStatus.FAILED) {
            String type = o.getStringValue("failureType").orNull();
            failure = new RuntimeException((type == null || type.isBlank() ? "turn failed" : type)
                    + (msg == null ? "" : ": " + msg));
        }
        return new NaruTurnResult(status, pending, lagged, failure);
    }

    /** Message store for a task handle; scope is resolved each time in case visibility moved. */
    public net.thevpc.naru.api.store.NaruMessageStore taskMessages(long taskId) {
        NaruSessionScope scope = store.scopeOf(uuid()).orElseGet(this::scopeForNewState);
        return store.tasks(uuid(), scope).messages(taskId);
    }

    /**
     * This session's versions, with the scope resolved on every call rather than captured once.
     *
     * <p>A session moves — {@code setVisibility(PUBLIC)} writes it into the other scope — and a
     * handle built at open time would keep reading the folder it left behind, quietly, returning a
     * version list for a session that is no longer there. Resolving per call costs one directory
     * lookup and makes that impossible.
     *
     * <p>A session that has never been saved has no folder at all, and the store answers that with
     * {@code IllegalArgumentException: no session <uuid>}. A versions panel asks before the first
     * save is a normal thing to do, so reads report "no versions" and only a write — a commit, a
     * label — says why it cannot happen.
     */
    @Override
    public NaruSessionVersionStore versionStore() {
        return new NaruSessionVersionStore() {
            private NaruSessionVersionStore bound() {
                NaruSessionScope scope = store.scopeOf(uuid()).orElseGet(NaruSessionImpl.this::scopeForNewState);
                return store.exists(uuid(), scope) ? store.versions(uuid(), scope) : UNSAVED_VERSIONS;
            }

            @Override
            public NOptional<NaruVersionRef> head() {
                return bound().head();
            }

            @Override
            public java.util.List<NaruVersionRef> list() {
                return bound().list();
            }

            @Override
            public NOptional<NaruVersionRef> find(String seqOrLabel) {
                return bound().find(seqOrLabel);
            }

            @Override
            public NaruVersionRef commit(String reason, String label, NaruRestoreResult.Snapshot snapshot) {
                NaruVersionRef committed = bound().commit(reason, label, snapshot);
                fireVersionCommitted(committed, reason, label);
                return committed;
            }

            @Override
            public NaruVersionRef commit(String reason, String label) {
                return versionAction(() -> {
                    NaruSessionVersionStore target = bound();
                    NaruVersionRef committed;
                    if (target == UNSAVED_VERSIONS) {
                        // let the unsaved handle say why, including the save() instruction
                        committed = target.commit(reason, label, null);
                    } else {
                        NaruSessionState snapshot = captureVersionState();
                        committed = target.commit(reason, label, () -> snapshot);
                    }
                    fireVersionCommitted(committed, reason, label);
                    return committed;
                });
            }

            @Override
            public NaruVersionRef label(String seqOrLabel, String label) {
                return bound().label(seqOrLabel, label);
            }

            @Override
            public boolean restore(String seqOrLabel, NaruRestoreResult.Sink sink) {
                return bound().restore(seqOrLabel, sink);
            }

            @Override
            public NaruRestoreResult restore(String seqOrLabel) {
                NaruRestoreResult result = versionAction(() -> {
                    NaruSessionVersionStore target = bound();
                    NaruSessionState[] loaded = new NaruSessionState[1];
                    boolean found = target.restore(seqOrLabel, state -> loaded[0] = state);
                    if (!found) {
                        throw new IllegalArgumentException("no such version: " + seqOrLabel);
                    }
                    if (loaded[0] == null) {
                        throw new IllegalStateException("version produced no state: " + seqOrLabel);
                    }
                    NaruVersionRef restoredVersion = target.find(seqOrLabel).orNull();
                    if (restoredVersion != null) {
                        fireVersionRestore(restoredVersion);
                    }
                    NaruSessionScope scope = store.scopeOf(uuid()).orElseGet(NaruSessionImpl.this::scopeForNewState);
                    return applyVersionState(seqOrLabel, loaded[0], scope);
                });
                fireReloaded();
                for (NaruSessionListener listener : sessionListeners) {
                    listener.onSessionReloaded(NaruSessionImpl.this);
                }
                return result;
            }

            @Override
            public NaruRestoreResult.Diff diff(String from, String to) {
                return bound().diff(from, to);
            }

            @Override
            public NaruGcResult gc(NaruVersionPolicy policy) {
                return bound().gc(policy);
            }
        };
    }

    private void fireVersionCommitted(NaruVersionRef version, String reason, String label) {
        if (version == null) {
            return;
        }
        for (NaruSessionExtension extension : registry.sessionExtensions()) {
            try {
                extension.onVersionCommitted(this, version, reason, label);
            } catch (Exception e) {
                log(NaruLogMode.SCRIPT, NMsg.ofC(
                        "session extension '%s' failed after version %s commit: %s",
                        extension.name(), version.seq(), e.getMessage()).asWarning());
            }
        }
    }

    private void fireVersionRestore(NaruVersionRef version) {
        if (version == null) {
            return;
        }
        for (NaruSessionExtension extension : registry.sessionExtensions()) {
            try {
                extension.onVersionRestore(this, version);
            } catch (Exception e) {
                log(NaruLogMode.SCRIPT, NMsg.ofC(
                        "session extension '%s' failed before version %s restore: %s",
                        extension.name(), version.seq(), e.getMessage()).asWarning());
            }
        }
    }

    /**
     * Runs a version operation under the stop-the-world lock and unwraps its original runtime
     * exception, so callers see the documented {@link IllegalStateException} for an unsaved session
     * or {@link IllegalArgumentException} for an unknown version rather than an ExecutionException
     * wrapper from the workspace action queue.
     */
    private <T> T versionAction(NCallable<T> action) {
        try {
            return stopTheWorldAndWait(action);
        } catch (RuntimeException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof java.util.concurrent.ExecutionException ee
                    && ee.getCause() instanceof RuntimeException original) {
                throw original;
            }
            if (cause instanceof RuntimeException original) {
                throw original;
            }
            throw ex;
        }
    }

    /**
     * Captures the live session as a self-contained version snapshot. Called under
     * {@link #stopTheWorldAndWait} so workers cannot mutate tasks while the state is assembled.
     */
    private NaruSessionState captureVersionState() {
        NaruSessionData data = sessionData();
        // The live store's optimistic-lock counter is persistence metadata, not session content:
        // hashing it into the version manifest would make two identical states commit twice.
        data.version(0);
        NaruSessionState state = new NaruSessionState(data);
        NaruSessionScope scope = store.scopeOf(uuid()).orElseGet(this::scopeForNewState);
        for (NaruTask task : tasks.values()) {
            NaruTaskImpl impl = (NaruTaskImpl) task;
            NElement skeleton = impl.toSkeletonElement();
            List<NaruMessage> history;
            if (impl.isHistoryLoaded()) {
                history = new ArrayList<>(impl.loadedHistorySnapshot());
            } else {
                try {
                    history = store.loadHistory(uuid(), scope, task.id());
                } catch (RuntimeException ex) {
                    history = new ArrayList<>();
                }
            }
            state.tasks().put(task.id(), NaruTaskState.of(
                    task.id(), skeleton, new ArrayList<>(), history == null ? new ArrayList<>() : history));
        }
        for (Map.Entry<String, NaruRoutine> entry : routines.entrySet()) {
            try {
                NElement routine = entry.getValue().toElement();
                if (routine != null) {
                    state.routines().put(entry.getKey(), routine);
                }
            } catch (RuntimeException ignored) {
                // a single unreadable routine must not prevent saving the rest of the snapshot
            }
        }
        for (NaruSessionExtension extension : registry.sessionExtensions()) {
            try {
                NElement extensionState = extension.save(this);
                if (extensionState != null) {
                    state.extensions().put(extension.name(), extensionState);
                }
            } catch (RuntimeException ignored) {
                // same isolation as saveSessionExtensions: one broken extension does not lose the snapshot
            }
        }
        return state;
    }

    /**
     * Applies a version snapshot to the live session and writes it back to the current store so
     * the restore survives a restart. Called under {@link #stopTheWorldAndWait}.
     */
    private NaruRestoreResult applyVersionState(String version, NaruSessionState state,
                                                NaruSessionScope scope) {
        List<String> problems = new ArrayList<>();
        NaruSessionData data = state.session();
        NObjectElement o = data.toElement().asObject().get();
        adoptStoredName(o);
        this.creationInstant = NUtils.firstNonNull(data.creationInstant(), Instant.now());
        this.modificationInstant = NUtils.firstNonNull(data.modificationInstant(), creationInstant);
        this.pendingInputRequests.clear();
        NElement mv = o.get("model").orElse(null);
        this.model = mv == null || mv.isNull() ? null : new NaruModelConfig(mv);
        this.sessionDir = data.sessionDir() == null ? sessionDir : NPath.of(data.sessionDir());
        this.workingDir = data.workingDir() == null ? workingDir : NPath.of(data.workingDir());
        this.projectId = data.projectId();
        this.userName = data.user();
        this.turnOutcomes.clear();
        NElement outcomesElement = data.turnOutcomes();
        if (outcomesElement != null && outcomesElement.isAnyObject()) {
            for (var pair : outcomesElement.asObject().get().namedPairs()) {
                String key = pair.key().asStringValue().orNull();
                NaruTurnResult result = decodeTurnOutcome(pair.value());
                if (key != null && result != null) {
                    this.turnOutcomes.put(key, result);
                }
            }
        }
        env.clear();
        for (Map.Entry<String, NElement> e : data.env().entrySet()) {
            env.put(e.getKey(), NOptional.ofNullable(e.getValue()));
        }

        routines.clear();
        persistedRoutineStates.clear();
        for (Map.Entry<String, NElement> e : state.routines().entrySet()) {
            if (e.getValue() == null) {
                continue;
            }
            try {
                NaruRoutineMem routine = new NaruRoutineMem(e.getValue());
                routines.put(e.getKey(), routine);
            } catch (RuntimeException ex) {
                problems.add("routine " + e.getKey() + ": " + ex.getMessage());
            }
        }

        tasks.clear();
        persistedTaskStates.clear();
        persistedHistories.clear();
        persistedTaskMessageIds.clear();
        long maxLong = -1;
        int restoredTasks = 0;
        long restoredMessages = 0;
        for (Map.Entry<Long, NaruTaskState> e : state.tasks().entrySet()) {
            NaruTaskState ts = e.getValue();
            if (ts == null || ts.skeleton() == null || ts.skeleton().isNull()
                    || !ts.skeleton().isAnyObject()) {
                problems.add("task " + e.getKey() + " has no usable skeleton");
                continue;
            }
            try {
                NaruTaskImpl task = new NaruTaskImpl(withHistory(ts), this);
                tasks.put(task.id(), task);
                persistedTaskStates.put(task.id(), ts.skeleton().toString());
                persistedTaskMessageIds.put(task.id(), new LinkedHashSet<>());
                if (task.status() == NaruTaskStatus.BLOCKED_ON_INPUT) {
                    NaruInputRequest request = new TaskInputRequest(task);
                    pendingInputRequests.put(request.requestId(), request);
                }
                maxLong = Math.max(maxLong, task.id());
                restoredTasks++;
                restoredMessages += ts.history() == null ? 0 : ts.history().size();
            } catch (RuntimeException ex) {
                problems.add("task " + e.getKey() + ": " + ex.getMessage());
            }
        }
        if (maxLong >= 0) {
            long finalMax = maxLong;
            maxTaskId.updateAndGet(current -> Math.max(current, finalMax));
        }

        persistedExtensionStates.clear();
        for (NaruSessionExtension extension : registry.sessionExtensions()) {
            try {
                NElement extensionState = state.extensions().get(extension.name());
                extension.load(this, extensionState);
                if (extensionState != null) {
                    persistedExtensionStates.put(extension.name(), extensionState.toString());
                }
                extension.open(this);
            } catch (RuntimeException ex) {
                problems.add("extension " + extension.name() + ": " + ex.getMessage());
            }
        }

        restoringVersion = true;
        try {
            writeToStore(scope);
        } catch (RuntimeException ex) {
            problems.add("could not persist restored state: " + ex.getMessage());
        } finally {
            restoringVersion = false;
        }
        ((NaruSchedulerImpl) scheduler).reloadState();
        return new NaruRestoreResult(version, restoredTasks, state.tasks().size(),
                restoredMessages, problems);
    }

    /** What a never-saved session reports: nothing to read, and a reason for anything that writes. */
    private static final NaruSessionVersionStore UNSAVED_VERSIONS = new NaruSessionVersionStore() {
        private IllegalStateException unsaved() {
            return new IllegalStateException(
                    "this session has never been saved, so there is no state to version; call save() first");
        }

        @Override
        public NOptional<NaruVersionRef> head() {
            return NOptional.ofNamedEmpty(NMsg.ofC("session has never been saved"));
        }

        @Override
        public java.util.List<NaruVersionRef> list() {
            return java.util.Collections.emptyList();
        }

        @Override
        public NOptional<NaruVersionRef> find(String seqOrLabel) {
            return NOptional.ofNamedEmpty(NMsg.ofC("session has never been saved"));
        }

        @Override
        public NaruVersionRef commit(String reason, String label, NaruRestoreResult.Snapshot snapshot) {
            throw unsaved();
        }

        @Override
        public NaruVersionRef label(String seqOrLabel, String label) {
            throw unsaved();
        }

        @Override
        public boolean restore(String seqOrLabel, NaruRestoreResult.Sink sink) {
            throw unsaved();
        }

        @Override
        public NaruRestoreResult.Diff diff(String from, String to) {
            throw unsaved();
        }

        @Override
        public NaruGcResult gc(NaruVersionPolicy policy) {
            throw unsaved();
        }
    };

    @Override
    public NaruRegistry registry() {
        // See eventLog(): a worker can be mid-tick when the session is marked stopped, and the
        // registry is a lookup of things that outlive the session, not new work being started.
        return registry;
    }

    @Override
    public long foregroundTaskId() {
        // Asked from the terminal path itself, so it must answer even while winding down --
        // rejecting here would turn an ordinary task ending into a scheduler worker failure.
        return foregroundTaskId;
    }

    @Override
    public NaruSession foregroundTaskId(long taskId) {
        ensureNotStopped();
        this.foregroundTaskId = taskId;
        return this;
    }


    @Override
    public NaruSession start() {
        ensureNotStopped();
        if (running) {
            return this;
        }
        running = true;
        // The interaction owns whatever thread it needs, and starts none at all when it is
        // headless. Opening it before the scheduler means input can be accepted from the
        // moment the first task starts asking.
        interaction.open(this);
        if (resumedFromStore) {
            for (NaruToolset toolset : registry.toolsets()) toolset.onResume(this);
            // Restartable toolsets stay suspended until a tool is looked up; pinned ones open now.
            // Avoid calling registry.tools() here for onResume on tools because that lookup would
            // eagerly open the lazy toolsets we are deliberately keeping asleep.
            for (NaruToolset toolset : registry.toolsets()) {
                if (toolset.hibernationPolicy() != NaruHibernationPolicy.RESTARTABLE) {
                    for (NaruTool tool : toolset.tools()) tool.onResume(this);
                }
            }
            registry.resumeToolsets();
            // The persisted task skeleton restores BLOCKED_ON_INPUT tasks and their request
            // objects, but the previous interaction host is gone. Re-publish those requests
            // to the new host so a resumed desktop session can accept input immediately.
            for (NaruInputRequest request : pendingInputRequests.values()) {
                interaction.requestInput(request);
            }
        } else {
            registry.openToolsets();
        }

        notifySessionStart();
        if (sessionListener != null) {
            sessionListener.sessionStarted(this);
        }
        for (NaruSessionListener listener : sessionListeners) {
            listener.sessionStarted(this);
        }
        // Start the scheduler last: a task that finishes instantly (e.g. a bare "noop")
        // auto-stops the session when the last task deregisters, and that stop must find
        // the session already registered with its listeners. Otherwise sessionStarted fires
        // after sessionStopped, the agent-side removal is a no-op, and the session stays in
        // the agent's live-session set forever (NaruAgentSessionsTest.concurrentSessionChurnIsSafe).
        scheduler.start();
        return this;
    }

    @Override
    public boolean isRunning() {
        return running && !stopped;
    }

    @Override
    public NaruSession stop() {
        if (!running) {
            return this;
        }
        if (stopped || stopping) {
            // 'stopping' catches the reentrant call: killing a task below deregisters it, and
            // deregistering the last task stops the session. Without this the whole teardown
            // below would run twice, announcing the stop to every listener twice.
            return this;
        }
        stopping = true;
        // Stopping does not drive tasks to a terminal state, so anything still running would
        // keep anyone waiting on it blocked forever. Kill them while the session is still able
        // to record the transition -- a task that reports its own ending calls back into
        // onTerminated(), which insists the session is not yet stopped -- and before closing
        // the interaction below, since closing it cancels a pending input request and would
        // race this to decide who reports the ending.
        //
        // A task is its own handle, so this needs no registry of waiting callers: reaching
        // into each live task is enough, and the list it walks is the one it already keeps.
        for (NaruTask task : new ArrayList<>(tasks.values())) {
            task.cancel("session stopped");
        }
        stopped = true;
        scheduler.shutdown();
        running = false;
        registry.close();
        // close the interaction before announcing the stop: that cancels any input request
        // still waiting, so a worker is never left blocked on a question the host is gone
        // for. The terminal interaction also shuts down its readline thread here.
        interaction.close();
        if (sessionListener != null) {
            sessionListener.sessionStopped(this);
        }
        for (NaruSessionListener listener : sessionListeners) {
            listener.sessionStopped(this);
        }
        return this;
    }

    @Override
    public void addSessionListener(NaruSessionListener listener) {
        ensureNotStopped();
        if (listener != null) {
            sessionListeners.add(listener);
        }
    }

    @Override
    public void addUsageListener(NaruSessionUsageListener listener) {
        if (listener != null) {
            usageListeners.add(listener);
        }
    }

    @Override
    public void removeUsageListener(NaruSessionUsageListener listener) {
        usageListeners.remove(listener);
    }

    @Override
    public void addModelCallListener(NaruModelCallListener listener) {
        if (listener != null) {
            modelCallListeners.add(listener);
        }
    }

    @Override
    public void removeModelCallListener(NaruModelCallListener listener) {
        modelCallListeners.remove(listener);
    }

    /**
     * Announces a completed model call to every usage listener.
     * <p>
     * A listener that throws is skipped rather than allowed to fail the call it is only
     * observing: metering and rate-limit reporting are side channels, and a broken one
     * must not cost the user their answer.
     */
    @Override
    public void reportModelCallUsage(NaruTask task, NaruModelKey model, long promptTokens, long completionTokens,
                                   long cacheWriteTokens, long cacheReadTokens,
                                   Map<String, String> labels, NDuration duration) {
        reportModelCallUsage(task, model, promptTokens, completionTokens, cacheWriteTokens,
                cacheReadTokens, -1, labels, duration);
    }

    @Override
    public void reportModelCallUsage(NaruTask task, NaruModelKey model, long promptTokens, long completionTokens,
                                   long cacheWriteTokens, long cacheReadTokens, long thinkingTokens,
                                   Map<String, String> labels, NDuration duration) {
        Map<String, String> useLabels = labels == null ? Map.of() : labels;
        for (NaruSessionUsageListener l : usageListeners) {
            try {
                l.onModelCall(task, model, promptTokens, completionTokens, cacheWriteTokens, cacheReadTokens,
                        thinkingTokens, useLabels, duration);
            } catch (Exception ex) {
                log(NaruLogMode.SCRIPT, NMsg.ofC(
                        "usage listener %s failed on model call: %s", l.getClass().getSimpleName(), ex.getMessage()));
            }
        }
    }

    /**
     * Announces a completed model call to every model call listener.
     * <p>
     * A listener that throws is skipped rather than allowed to fail the call it is only
     * observing: inspection must never be able to fail a model call.
     */
    public void fireModelCall(NaruTask task, NaruModelKey model, NaruModelRequest request, NaruResponse response, NDuration duration) {
        for (NaruModelCallListener l : modelCallListeners) {
            try {
                l.onModelCall(task, model, request, response, duration);
            } catch (Exception ex) {
                log(NaruLogMode.SCRIPT, NMsg.ofC(
                        "model call listener %s failed on model call: %s", l.getClass().getSimpleName(), ex.getMessage()));
            }
        }
    }

    @Override
    public void reportProviderRateLimits(NaruProviderRateLimitInfo info) {
        if (info == null) {
            return;
        }
        for (NaruSessionUsageListener l : usageListeners) {
            try {
                l.onProviderRateLimits(info);
            } catch (Exception ex) {
                log(NaruLogMode.SCRIPT, NMsg.ofC(
                        "usage listener %s failed on rate limits: %s", l.getClass().getSimpleName(), ex.getMessage()));
            }
        }
    }

    @Override
    public void removeSessionListener(NaruSessionListener listener) {
        ensureNotStopped();
        if (listener != null) {
            sessionListeners.remove(listener);
        }
    }

    @Override
    public NaruSession waitFor() {
        // Note: intentionally not calling ensureNotStopped() here. In batch usage the
        // session commonly finishes (and therefore stops itself) before waitFor() is
        // even called; that race must simply return instead of throwing.
        // Only the scheduler is awaited. The interaction closes itself in stop(), and a
        // headless session has no thread to wait for at all.
        scheduler.awaitTermination();
        return this;
    }

    @Override
    public String systemPrompt() {
        return systemPrompt;
    }

    @Override
    public NaruSession systemPrompt(String systemPrompt) {
        ensureNotStopped();
        this.systemPrompt = systemPrompt;
        return this;
    }

    public void onTerminated(long tid) {
        // deliberately not guarded on 'stopped', for the same reason onTaskStatusChanged is
        // not: this is a notification that a task reached a terminal state, and a session can
        // reach that state *because* it was stopped. Guarding here used to throw out of
        // NaruTaskImpl.status() before the transition was published, so a task killed after
        // its session stopped never reported KILLED to anyone -- including a task
        // awaiting it, which then waited forever.
        if (foregroundTaskId() == tid) {
            foregroundTaskId(-1);
        }
        if (tasks.containsKey(tid)) {
            NaruTask current = tasks.get(tid);
            if (deferTaskCheckpoints || (current != null && current.isConversation())) {
                // Persist terminal conversations before retaining them as zombies. Jobs keep
                // their existing deregistration path and are checkpointed by their turn.
                writeToStore(scopeForNewState());
            }
            NaruTask i = tasks.get(tid);
            boolean zombie = i.isConversation();
            if (!zombie) {
                tasks.remove(tid);
                notifyTaskDeregistered(tid);
            }
            Map<String, NElement> payload = NMaps.of(
                    "status", NElement.of(i.status().name()),
                    "name", NElement.of(i.name())
            );
            ((NaruSchedulerImpl) scheduler).onTerminated(tid);
            eventLog.append(new NaruEvent(
                    NaruEvent.TASK_TERMINATED,
                    payload, tid, i.parentId(), Instant.now(), NaruEventTargets.ofEveryone(), NaruRetentionPolicies.ofDefault()));
            if (!hasLiveTasks()) {
                stop();
            }
        }
    }

    /**
     * Tells each installed extension that a task has left the session, so per-task state
     * does not accumulate dead ids. One broken extension must not cost the terminal
     * transition, hence the catch.
     */
    private void notifyTaskDeregistered(long tid) {
        for (NaruSessionExtension extension : registry.sessionExtensions()) {
            try {
                extension.onTaskDeregistered(this, tid);
            } catch (Exception e) {
                log(NaruLogMode.SCRIPT, NMsg.ofC(
                        "session extension '%s' failed on task %s deregistration: %s",
                        extension.name(), tid, e.getMessage()).asError());
            }
        }
    }

    /**
     * Dispatches a task status transition to session listeners.
     * <p>
     * Note that {@link #onTerminated(long)} runs first for terminal states and
     * unregisters the task, so a listener must use the {@code task} argument
     * rather than {@code findTask(id)} — by the time it is called the lookup
     * already returns empty.
     */
    public void onTaskStatusChanged(NaruTask task, NaruTaskStatus oldStatus, NaruTaskStatus newStatus) {
        // a task waiting for input or done is the end of a turn: what it wrote must be durable
        if (newStatus == NaruTaskStatus.BLOCKED_ON_INPUT || newStatus.isCompleted()) {
            syncStore();
        }
        // deliberately not guarded on 'stopped': onTerminated() stops the session when the
        // last task dies, and a listener must still observe that final transition
        try {
            if (sessionListener != null) {
                sessionListener.onTaskStatusChanged(task, oldStatus, newStatus);
            }
        } catch (Throwable error) {
            // must not escape: this runs inside NaruTaskImpl.status(), so a
            // throwing listener would otherwise fail the task being ticked
            log(NaruLogMode.SCHEDULER, NMsg.ofC("[%s] session listener failed on task %s: %s",
                    error, task.id(), newStatus).asError());
        }
        for (NaruSessionListener listener : sessionListeners) {
            try {
                listener.onTaskStatusChanged(task, oldStatus, newStatus);
            } catch (Throwable error) {
                // must not escape: this runs inside NaruTaskImpl.status(), so a
                // throwing listener would otherwise fail the task being ticked
                log(NaruLogMode.SCHEDULER, NMsg.ofC("[%s] session listener failed on task %s: %s",
                        error, task.id(), newStatus).asError());
            }
        }
    }

    /**
     * Dispatches a granted-tool-tag change to session listeners — see
     * {@link NaruSessionListener#onToolTagsChanged(NaruTask)}. A throwing listener is logged, not
     * propagated: the grant has already happened and must not be failed by its mirror.
     */
    public void fireToolTagsChanged(NaruTask task) {
        fireTaskPermissionChange(task, false);
    }

    /** See {@link NaruSessionListener#onToolExclusionsChanged(NaruTask)}. */
    public void fireToolExclusionsChanged(NaruTask task) {
        fireTaskPermissionChange(task, true);
    }

    private void fireTaskPermissionChange(NaruTask task, boolean exclusions) {
        try {
            if (sessionListener != null) {
                if (exclusions) {
                    sessionListener.onToolExclusionsChanged(task);
                } else {
                    sessionListener.onToolTagsChanged(task);
                }
            }
        } catch (Throwable error) {
            log(NaruLogMode.SCHEDULER, NMsg.ofC("[%s] session listener failed on the %s of task %s",
                    error, exclusions ? "tool exclusions" : "tool tags", task.id()).asError());
        }
        for (NaruSessionListener listener : sessionListeners) {
            try {
                if (exclusions) {
                    listener.onToolExclusionsChanged(task);
                } else {
                    listener.onToolTagsChanged(task);
                }
            } catch (Throwable error) {
                log(NaruLogMode.SCHEDULER, NMsg.ofC("[%s] session listener failed on the %s of task %s",
                        error, exclusions ? "tool exclusions" : "tool tags", task.id()).asError());
            }
        }
    }

    @Override
    public NaruSessionEventLog eventLog() {
        // Deliberately not guarded by ensureNotStopped(). Stopping does not wait for the
        // scheduler workers to finish -- shutdown only asks them to stop, and a worker part way
        // through a tick keeps going for a moment -- so a worker can reach this after the
        // session was marked stopped. Throwing here killed the worker from inside the inbox
        // drain, which is the one place that can least afford to die. The log is also how a
        // caller inspects a session that has stopped, so it has to stay readable regardless.
        return eventLog;
    }

    @Override
    public long[] findTaskIdsByParent(long taskId) {
        ensureNotStopped();
        Set<Long> ids = new HashSet<>();
        for (NaruTask t : tasks.values()) {
            if (t.parentId() == taskId) {
                ids.add(t.id());
            }
        }
        return ids.stream().mapToLong(x -> x).toArray();
    }


//    public String resolveRoutineUuid(String uuidOrName) {
//        List<NaruResourceInfo> list = routines();
//        for (NaruResourceInfo s : list) {
//            if (Objects.equals(s.getUuid(), uuidOrName)) {
//                return s.getUuid();
//            }
//        }
//        for (NaruResourceInfo s : list) {
//            if (Objects.equals(NStringUtils.strip(s.getName()), NStringUtils.strip(uuidOrName))) {
//                return s.getUuid();
//            }
//        }
//        if (Objects.equals(session.name(), uuidOrName)) {
//            return session.uuid();
//        }
//        Integer index = NLiteral.of(uuidOrName).asInt().orNull();
//        if (index != null) {
//            if (index - 1 >= 0 && index - 1 < list.size()) {
//                return list.get(index - 1).getUuid();
//            }
//        }
//        return null;
//    }

//    @Override
//    public NaruRoutine ensureRoutineExists(String routineName, NaruVisibility visibilityOnCreate, NaruTask naruTask) {
//        routineName = NStringUtils.firstNonBlankStripped(routineName, "main");
//        NaruRoutine rt = routine(routineName, naruTask).orNull();
//        if (rt != null) {
//            return rt;
//        }
//        if (NaruUtils.isPath(routineName) || NBlankable.isBlank(routineName)) {
//            throw new NIllegalArgumentException(NMsg.ofC("Invalid routine name: %s", routineName));
//        } else {
//            return session.ensureRoutineExists(routineName);
//        }
//    }

//    @Override
//    public NaruRoutine newRoutine(String routineName, NaruTask naruTask) {
//        if (NaruUtils.isPath(routineName) || NBlankable.isBlank(routineName)) {
//            throw new NIllegalArgumentException(NMsg.ofC("Invalid routine name: %s", routineName));
//        } else {
//            NaruRoutine rt = routine(routineName, naruTask).orNull();
//            if (rt != null) {
//                throw new NIllegalArgumentException(NMsg.ofC("Routine already exist name: %s", routineName));
//            }
//            return session.ensureRoutineExists(routineName);
//        }
//    }

    @Override
    public List<NaruResourceInfo> routines() {
        return routines.entrySet().stream().map(x -> {
            return new NaruResourceInfo()
                    .setName(x.getKey())
                    .setCreationInstant(x.getValue().creationInstant())
                    .setModificationInstant(x.getValue().modificationInstant())
                    .setVisibility(x.getValue().visibility())
                    .setUuid(x.getValue().uuid());
        }).sorted((o1, o2) -> o2.getModificationInstant().compareTo(o1.getModificationInstant())).collect(Collectors.toList());
    }


    @Override
    public Map<String, NElement> sessionEnv() {
        return env.entrySet().stream().collect(Collectors.toMap(x -> x.getKey(), x -> x.getValue().orNull()));
    }

    @Override
    public NOptional<NaruRoutine> routine(String nameOrPath, NaruTask task, boolean orCreate) {
        if (ImplNaruUtils.isPath(nameOrPath)) {
            NPath path = NPath.of(nameOrPath).toAbsolute(task.workingDir());
            if (path.exists()) {
                return RoutineHelper.loadFileRoutine(path, true);
            }
            if (!path.name().endsWith(".naru") && !path.name().endsWith(".")) {
                path = NPath.of(nameOrPath + ".naru").toAbsolute(task.workingDir());
                if (path.exists()) {
                    return RoutineHelper.loadFileRoutine(path, true);
                }
            }
        } else if (ImplNaruUtils.isValidRoutineName(nameOrPath)) {
            NaruRoutine r = routines.get(nameOrPath);
            if (r != null) {
                return NOptional.of(r);
            }
        }
        NPath path = NPath.of(nameOrPath).toAbsolute(task.workingDir());
        if (path.exists()) {
            return RoutineHelper.loadFileRoutine(path, true);
        }
        if (!path.name().endsWith(".naru") && !path.name().endsWith(".")) {
            path = NPath.of(nameOrPath + ".naru").toAbsolute(task.workingDir());
            if (path.exists()) {
                return RoutineHelper.loadFileRoutine(path, true);
            }
        }
        if (ImplNaruUtils.isValidRoutineName(nameOrPath) && orCreate) {
            return NOptional.of(routines.computeIfAbsent(nameOrPath, x ->
                    new NaruRoutineMem(UUID.randomUUID().toString(), x, getVisibility())));
        }
        return NOptional.ofEmpty(NMsg.ofC("Error statement: routine not found %s", nameOrPath));
    }

    /**
     * Writes one task, without the rest of the session.
     *
     * <p>Cheaper than {@link #persist()}, and the store's history reconciliation is what
     * makes it cheap: only the messages that are new get written, so appending to a long
     * conversation costs one file rather than the whole conversation.
     */
    public void fireChangedTask(long id) {
        if (deferTaskCheckpoints) return;
        checkpointTask(id);
    }

    /**
     * Configures the backend turn's message-boundary checkpoint policy.
     */
    public void configureTurnPersistence(boolean defer, boolean eachMessage) {
        this.deferTaskCheckpoints = defer;
        this.checkpointEachMessage = eachMessage;
    }

    /**
     * Stores a task whose history is in memory, writing as little as the change needs.
     * <p>
     * When the messages the store already holds are untouched (same objects, same
     * {@link NaruMessage#revision()}) only the new ones are appended. Anything else (a message
     * edited, removed or inserted, or no record of what was stored) rewrites the history.
     * Deciding used to mean serialising the whole history and comparing strings, on every
     * message of every turn.
     *
     * @param beforeWrite runs once, only when something is written
     */
    private void persistLoadedTask(NaruTaskImpl impl, NaruSessionScope scope, NElement skeleton,
                                   String skeletonHash, Runnable beforeWrite) {
        long id = impl.id();
        List<NaruMessage> current = impl.loadedHistorySnapshot();
        PersistedHistory stored = persistedHistories.get(id);
        List<NaruMessage> appended = stored == null ? null : stored.appendedIn(current);
        boolean skeletonChanged = !skeletonHash.equals(persistedTaskStates.get(id));
        if (appended != null && appended.isEmpty() && !skeletonChanged) {
            return;
        }
        beforeWrite.run();
        List<String> ids;
        if (appended == null) {
            ids = store.saveTaskAndGetHistoryIds(uuid(), scope, NaruTaskState.of(id, skeleton, List.of(), current));
        } else if (appended.isEmpty()) {
            store.saveTaskSkeleton(uuid(), scope, NaruTaskState.of(id, skeleton, stored.ids(), List.of()));
            ids = stored.ids();
        } else {
            ids = store.appendHistory(uuid(), scope, id, skeleton, stored.ids(), appended);
        }
        Set<String> oldIds = persistedTaskMessageIds.computeIfAbsent(id, x -> new LinkedHashSet<>());
        for (String cursor : ids) {
            if (oldIds.add(cursor)) {
                if (!restoringVersion) {
                    if (sessionListener != null) sessionListener.onMessageComplete(id, cursor);
                    for (NaruSessionListener listener : sessionListeners) listener.onMessageComplete(id, cursor);
                }
            }
        }
        persistedTaskStates.put(id, skeletonHash);
        PersistedHistory now = PersistedHistory.of(current, ids);
        if (now == null) {
            persistedHistories.remove(id);
        } else {
            persistedHistories.put(id, now);
        }
    }

    /**
     * A task's history as the store holds it: the message objects, the revision each had when
     * stored, and their store ids, in order.
     */
    private static final class PersistedHistory {
        private final List<NaruMessage> messages;
        private final long[] revisions;
        private final List<String> ids;

        private PersistedHistory(List<NaruMessage> messages, List<String> ids) {
            this.messages = List.copyOf(messages);
            this.revisions = new long[messages.size()];
            for (int i = 0; i < revisions.length; i++) {
                revisions[i] = messages.get(i).revision();
            }
            this.ids = List.copyOf(ids);
        }

        /** {@code null} when the ids do not name the messages one to one. */
        static PersistedHistory of(List<NaruMessage> messages, List<String> ids) {
            return messages.size() == ids.size() ? new PersistedHistory(messages, ids) : null;
        }

        List<String> ids() {
            return ids;
        }

        /**
         * The messages {@code current} adds after the stored ones, or {@code null} when a stored
         * one is no longer there as it was stored.
         */
        List<NaruMessage> appendedIn(List<NaruMessage> current) {
            if (current.size() < messages.size()) {
                return null;
            }
            for (int i = 0; i < messages.size(); i++) {
                NaruMessage m = current.get(i);
                if (m != messages.get(i) || m.revision() != revisions[i]) {
                    return null;
                }
            }
            return new ArrayList<>(current.subList(messages.size(), current.size()));
        }
    }

    /**
     * Called after a complete history message has been added.
     */
    public void checkpointMessage(long taskId) {
        if (deferTaskCheckpoints && checkpointEachMessage) checkpointTask(taskId);
    }

    private synchronized void checkpointTask(long id) {
        NaruTask t = tasks.get(id);
        if (t == null) {
            return;
        }
        NaruSessionScope scope = store.scopeOf(uuid()).orElse(scopeForNewState());
        if (!store.exists(uuid(), scope)) {
            return;
        }
        try {
            NaruTaskImpl impl = (NaruTaskImpl) t;
            NElement skeleton = impl.toSkeletonElement();
            String skeletonHash = skeleton.toString();
            if (!impl.isHistoryLoaded()) {
                if (skeletonHash.equals(persistedTaskStates.get(id))) return;
                storeVersion = store.compareAndSetData(sessionData(), scope, storeVersion);
                NaruTaskState old = store.loadTaskSkeleton(uuid(), scope, id).orNull();
                if (old != null) store.saveTaskSkeleton(uuid(), scope,
                        NaruTaskState.of(id, skeleton, old.historyIds(), List.of()));
                persistedTaskStates.put(id, skeletonHash);
                return;
            }
            persistLoadedTask(impl, scope, skeleton, skeletonHash,
                    () -> storeVersion = store.compareAndSetData(sessionData(), scope, storeVersion));
        } catch (Exception ex) {
            if (ex instanceof NaruSessionConflictException conflict) throw conflict;
            log(NaruLogMode.SCHEDULER, NMsg.ofC(
                    "could not persist task %s: %s", id, ex.getMessage()).asError());
        }
    }
}
