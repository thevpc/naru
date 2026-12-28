package net.thevpc.naru.api.agent;

import net.thevpc.naru.api.access.NaruAccessPolicy;
import net.thevpc.naru.api.access.NaruActor;
import net.thevpc.naru.api.access.NaruPrincipal;
import net.thevpc.naru.api.model.*;
import net.thevpc.naru.api.routine.NaruRoutine;
import net.thevpc.naru.api.scheduler.NaruScheduler;
import net.thevpc.naru.api.scheduler.NaruSessionEventLog;
import net.thevpc.naru.api.spawn.NaruSpawnPolicy;
import net.thevpc.naru.api.spawn.NaruSpawnResolution;
import net.thevpc.naru.api.store.NaruSessionVersionStore;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.api.registry.NaruLineCompletion;
import net.thevpc.naru.api.registry.NaruRegistry;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.time.NDuration;
import net.thevpc.nuts.util.NOptional;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public interface NaruSession {
    /**
     * Returns the visibility scope of this session (public or private).
     *
     * @return the visibility scope, never null
     */
    NaruVisibility getVisibility();

    /**
     * Sets a throttle delay applied to each model call in this session.
     *
     * @param ms the delay in milliseconds
     * @return this session for chaining
     */
    NaruSession throttleDelay(long ms);

    /**
     * Returns the scheduler managing task execution and timing in this session.
     *
     * @return the scheduler, never null
     */
    NaruScheduler scheduler();

    /**
     * Sets the visibility scope of this session.
     *
     * @param visibility the visibility scope (public or private), must not be null
     * @return this session for chaining
     */
    NaruSession setVisibility(NaruVisibility visibility);

    /**
     * Returns the workspace (agent) that owns this session.
     *
     * @return the workspace, never null
     */
    NaruWorkspace agent();

    /**
     * The principal that owns this session — the user (or service identity) on
     * whose behalf every task in it runs. Never null.
     *
     * <p>It is the default owner of a spawned agent and the subject most rules
     * are written against; a task that was created without an explicit actor
     * inherits this one.
     */
    NaruPrincipal user();

    /** {@link #user()} as an acting principal (kind {@code USER}). Never null. */
    NaruActor userActor();

    /**
     * The transversal access policy for this session: one ordered rule set,
     * consulted by every domain (files, urls, tools, directives, shell).
     *
     * <p>It starts empty with a default effect of {@code ALLOW}, so nothing about
     * behaviour changes until a rule is written.
     */
    NaruAccessPolicy accessPolicy();

    /**
     * Checks whether the session has more statements to execute.
     *
     * @return true if there are more statements, false otherwise
     */
    boolean hasMoreStatements();

    /**
     * Returns the session directory used to resolve project-relative configuration and skills.
     *
     * @return the project directory path, never null
     */
    NPath sessionDir();

    /**
     * Changes the session directory and re-resolves everything that depends on it (WP7):
     * skill roots, context files, model defaults and init hooks. Per-task selections and
     * tag sets are kept; only availability is re-resolved, and a feature's doctor reports
     * what disappeared. Fires the {@code sessiondir-change} event.
     * <p>
     * Storage is not migrated: a session keeps writing to the store it was created with
     * (O9). {@code /sessiondir} is a navigation change, not a move of the session.
     */
    NaruSession sessionDir(NPath sessionDir);

    /**
     * Appends an explicitly named event to the session event log, with no task as its
     * source. Used for session-scoped hooks such as {@code session-start} and
     * {@code sessiondir-change}; task-scoped events go through
     * {@link NaruTask#fireEvent(String, java.util.Map, net.thevpc.naru.api.scheduler.NaruEventTarget, net.thevpc.naru.api.scheduler.NaruRetentionPolicy)}.
     */
    NaruSession fireEvent(String eventName, java.util.Map<String, NElement> payload);

    /**
     * Terminates the session, stopping all tasks and releasing resources.
     *
     * @return this session for chaining
     */
    NaruSession terminate();

    /**
     * Logs a message at the specified log mode.
     *
     * @param mode the log mode (e.g., INFO, WARN, ERROR)
     * @param s the message to log
     */
    void log(NaruLogMode mode, NMsg s);

    /**
     * Reports output together with the task that produced it. The default drops the id and
     * calls {@link #log(NaruLogMode, NMsg)}, so a session that has no per-task attribution is
     * still correct; {@code taskId} of {@code 0} means the session itself is the source.
     */
    default void log(NaruLogMode mode, NMsg s, long taskId) {
        log(mode, s);
    }

    /**
     * Reports a fragment of output that is still being produced, for a user who is
     * meant to watch it arrive. Fragments of one mode join in order; the last call
     * for a mode passes {@code end=true}.
     *
     * <p>The default reports through {@link #log}, so a session that has no notion of
     * streaming still shows every fragment -- as whole messages, and in the same text.
     * Only the output is at stake here, never the work: this is a side channel, and a
     * consumer that cannot draw incrementally must not lose the text.
     */
    default void logStream(NaruLogMode mode, NMsg fragment, boolean end) {
        log(mode, fragment);
    }

    /**
     * Streaming counterpart of {@link #log(NaruLogMode, NMsg, long)}: the fragment is attributed
     * to the task producing it. The default drops the id, so a session that streams without
     * attribution keeps behaving exactly as before.
     */
    default void logStream(NaruLogMode mode, NMsg fragment, boolean end, long taskId) {
        logStream(mode, fragment, end);
    }

    /**
     * Routes a typed tool-call lifecycle report to whoever is watching the session.
     *
     * <p>The default does nothing, so a session with no host for these events simply loses
     * them — the {@code PROGRESS} line the statement logs is unaffected. Implementations that
     * have an interaction forward it there. Nothing about the tool call itself depends on this:
     * it is a report of what already happened, and a consumer that throws is ignored.
     */
    default void reportToolCall(NaruToolCallEvent event) {
    }

    /**
     * Returns the current working directory for this session.
     *
     * @return the working directory path, never null
     */
    NPath workingDir();

    /**
     * Sets the working directory for this session.
     *
     * @param workingDir the working directory path, must not be null
     * @return this session for chaining
     */
    NaruSession workingDir(NPath workingDir);

    /**
     * The id of the project this session belongs to, or null when it is standalone.
     * A project is a grouping label plus creation-time initial values: this field is the
     * only link between the two, and moving a session changes nothing else — not
     * {@code sessionDir}, not {@code userName}, not {@code workingDir}, not the on-disk
     * location of the session's storage.
     */
    String projectId();

    /**
     * Re-points this session at a project (null detaches it). Changes only the
     * {@code projectId}; legal on a live session, where the write goes through this
     * session's own state and persists on the normal checkpoint path.
     */
    NaruSession projectId(String projectId);

    /**
     * The opaque user string carried by this session — a filter label, <b>not</b> the
     * {@link #user()} principal: no authentication, no permissions. Seeded from the
     * project at creation (or set explicitly) and never read through afterwards.
     *
     * @return the stored user string, or null
     */
    String userName();

    /** Sets the opaque {@link #userName()} string; blank clears it. Unrelated to {@link #user()}. */
    NaruSession user(String user);

    /**
     * Converts this session to an NElement representation for serialization.
     *
     * @return the element representation, never null
     */
    NElement toElement();

    /**
     * Returns the unique identifier of this session.
     *
     * @return the UUID string, never null
     */
    String uuid();

    /**
     * Reloads this session's state from the store it was last written to, discarding
     * anything in memory that is not there.
     *
     * <p>This is not a version restore: it reloads the current state, exactly as
     * {@code /session reload} does. To go back to an earlier state, use
     * {@code /session restore <version>}.
     */
    NaruSession restoreFromStore();

/**
     * Loads another session's state into this session by UUID.
     *
     * @param otherUuid the UUID of the session to load
     * @return this session for chaining
     */
    NaruSession load(String otherUuid);

    //    NaruSession reload();

    /**
     * Saves this session's state to the store, waiting for the write to complete.
     *
     * @return this session for chaining
     */
    NaruSession save();

    /**
     * Writes this session's state to the store, without waiting for the write to finish.
     *
     * <p>The fire-and-forget counterpart of {@link #save()}. Called after every statement of
     * every turn, so its cost has to be proportional to what changed -- which is why the
     * store writes history one message at a time rather than rewriting the conversation.
     */
    NaruSession persist();

    /**
     * Creates a copy of this session.
     *
     * @return a new session copy
     */
    NaruSession copy();

    /**
     * Resets the session to its initial state.
     *
     * @param preserveIdentity whether to preserve the session's identity (UUID, name)
     * @return this session for chaining
     */
    NaruSession reset(boolean preserveIdentity);

    /**
     * Returns the creation instant of this session.
     *
     * @return the creation instant, never null
     */
    Instant creationInstant();

    /**
     * Returns the last modification instant of this session.
     *
     * @return the modification instant, never null
     */
    Instant modificationInstant();

    /**
     * Returns the name of this session.
     *
     * <p>Never blank. A session that was never named reports the generated placeholder
     * ({@code Session N}) that {@link #nameSource()} says is owned by nobody; the number
     * comes from a counter the store keeps, so the label a user sees is the label that
     * gets stored and survives a restart.
     *
     * @return the session name, never null
     */
    String name();

    /**
     * Who last chose this session's name, and therefore who may change it next.
     *
     * <p>Never null: a session loaded from a store that predates the field reports
     * {@link NaruSessionNameSource#USER}, because a name a person typed is the likeliest
     * origin and the only cost of that reading is that no title is applied over it.
     */
    NaruSessionNameSource nameSource();

    /**
     * Sets the name of this session together with the authority that set it.
     *
     * <p>Name and source are one operation because they must never disagree: a rename that
     * stored the label and lost its source would let an automatic title overwrite a name
     * the user just typed. Validation is {@link NaruSessionNames#normalize(String)} --
     * trimmed, single line, capped -- and duplicates are allowed, since the uuid is the
     * identity and this is a label.
     *
     * @param name   the new name, not blank after normalizing
     * @param source who chose it
     * @return this session for chaining
     * @throws net.thevpc.nuts.util.NIllegalArgumentException when the name is empty
     */
    NaruSession rename(String name, NaruSessionNameSource source);

    /**
     * The catalog of sessions <b>saved to disk</b> in this project.
     * <p>
     * Distinct from {@link NaruWorkspace#sessions()}, which is the set of sessions currently
     * <i>running in this JVM</i>. Nothing here is live: these are directories under
     * {@code .naru/sessions/} that can be listed, restored, purged or deleted, and they
     * are not required to have ever been started in this process.
     */
    NaruSessionStoreManager sessionStoreManager();

    /**
     * This session's committed versions: list, label, diff, restore.
     * <p>
     * Scoped to this session on purpose. The underlying {@code NaruSessionStore} takes a
     * {@code (uuid, scope)} pair on every call, which makes it a handle on <em>every</em> saved
     * session in the project — including writes to ones that are not this one. A host that wants
     * the whole catalog asks {@link #sessionStoreManager()}; a host that wants this session's
     * history asks here, and cannot reach a neighbour by accident.
     */
    NaruSessionVersionStore versionStore();

    /**
     * Returns the registry of this session, providing access to tools, directives, and models.
     *
     * @return the registry, never null
     */
    NaruRegistry registry();

    /**
     * Finds a model configuration by name or ID.
     *
     * @param modelNameOrId the model name or ID to find
     * @return an optional containing the model config if found, empty otherwise
     */
    NOptional<NaruModelConfig> findModel(String modelNameOrId);

    /**
     * Snapshot of the models displayed by the last {@code /model} listing, in display
     * order. Positional indexes ({@code /model use <n>}) are resolved against this
     * persisted state first, so that a filtered listing such as {@code /model --free} or
     * {@code /model --provider=x} keeps its indexes valid even though filtering
     * renumbers the rows.
     *
     * @return last displayed models, or an empty list if no listing happened yet.
     */
    List<NaruModelKey> listedModels();

    /**
     * Records the models displayed by a {@code /model} listing so subsequent
     * {@code /model use <n>} calls resolve indexes against the same rows.
     */
    NaruSession setListedModels(List<NaruModelKey> models);

    /**
     * Every registration this session can use, by id: the merged view of the project's two
     * visibility files and the user's two, private fields overlaying public ones within each scope
     * and the project scope overlaying the user scope.
     *
     * <p>Values carry literal credentials unmasked — anything that prints them
     * must go through {@link net.thevpc.naru.api.model.NaruModelRegistration#masked()}.
     */
    Map<String, NaruModelRegistration> registrations();

    /**
     * Creates or replaces a registration in the project scope. Its fields are re-split across the
     * two visibility files as they are written: literal secrets private, everything else
     * (including {@code $NAME} references) public.
     */
    void putRegistration(NaruModelRegistration registration);

    /**
     * Creates or replaces a registration in one scope. {@code USER} writes the machine-wide
     * {@code ~/.naru} files — every project then sees it — while {@code PROJECT} writes this
     * workspace's own. A project registration of the same id overrides it field by field, or
     * replaces it outright when it names a different provider or protocol.
     */
    void putRegistration(NaruModelRegistration registration, NaruRegistrationScope scope);

    /**
     * Deletes a registration from the project scope's two files.
     *
     * @return true when it was present
     */
    boolean removeRegistration(String id);

    /**
     * Deletes a registration from one scope. Deleting a project override that sits on a user
     * registration uncovers the user registration rather than removing it; check
     * {@link #registrationOrigin(String)} before promising a delete.
     */
    boolean removeRegistration(String id, NaruRegistrationScope scope);

    /**
     * Which scope each field of a registration was read from, or empty when no file declares it —
     * the difference between "this registration is mine" and "this project only overrides my key".
     */
    NOptional<NaruRegistrationOrigin> registrationOrigin(String id);


    NOptional<NElement> getProjectEnv(String key);

    /**
     * The config value for a key from one specific visibility, or empty.
     *
     * <p>{@link #getProjectEnv(String)} reports the value but not which file supplied
     * it, and "which file" is what a person needs when an edit looks like it did
     * nothing -- a private value silently shadows the public one they just wrote.
     */
    NOptional<NElement> getProjectEnv(String key, NaruVisibility visibility);

    /**
     * Sets a project environment variable with the specified visibility.
     *
     * @param key the environment variable key, must not be null
     * @param value the value to set, can be null to unset
     * @param visibility the visibility scope (public or private), must not be null
     */
    void setProjectEnv(String key, NElement value, NaruVisibility visibility);

    /**
     * Gets a session environment variable.
     *
     * @param key the environment variable key, must not be null
     * @return an optional containing the value if present, empty otherwise
     */
    NOptional<NElement> getSessionEnv(String key);

    /**
     * Session env value, optionally walking the wider chain when the session env
     * does not hold the key.
     *
     * <p>The stores are consulted in the resolution order of the settings chain:
     * session env first, then the per-process agent env ({@code /set --agent}, shared
     * by every session but not persisted), then the on-disk project settings
     * ({@code .naru/.../env.tson}, private winning). {@code inherited=false} keeps the
     * lookup on the session env alone, exactly like {@link #getSessionEnv(String)}.
     *
     * <p>This is the narrow-to-wide half of the chain a task lookup completes:
     * {@link net.thevpc.naru.api.task.NaruTask#getTaskEnv(String, boolean)} with
     * {@code inherited=true} delegates here after exhausting the task env, so a tool
     * that reads a setting once through the task can be overridden at any level.
     */
    default NOptional<NElement> getSessionEnv(String key, boolean inherited) {
        NOptional<NElement> sessionValue = getSessionEnv(key);
        if (sessionValue.isPresent()) {
            return sessionValue;
        }
        if (inherited) {
            NaruWorkspace a = agent();
            if (a != null) {
                NaruEnv agentStore = a.agentEnv();
                if (agentStore != null) {
                    NOptional<NElement> agentValue = agentStore.get(key);
                    if (agentValue != null && agentValue.isPresent()) {
                        return NOptional.ofNullable(agentValue.get());
                    }
                }
                NaruEnv settings = a.env();
                if (settings != null) {
                    NOptional<NElement> settingsValue = settings.get(key);
                    if (settingsValue != null && settingsValue.isPresent()) {
                        return NOptional.ofNullable(settingsValue.get());
                    }
                }
            }
        }
        return NOptional.ofNamedEmpty(key);
    }

    /**
     * Unsets a session environment variable.
     *
     * @param key the environment variable key, must not be null
     * @return this session for chaining
     */
    NaruSession unsetSessionEnv(String key);

    /**
     * The session-level thinking default in neutral form. A task override still
     * wins; this is the value a new task inherits.
     */
    default net.thevpc.naru.api.model.NaruThinkingSetting thinkingSetting() {
        return net.thevpc.naru.api.model.NaruThinkingSupport.setting(this);
    }

    /**
     * Sets the session-level thinking default. The same validation and event path
     * as a task change, with {@code taskId = -1} in the payload.
     */
    default net.thevpc.naru.api.model.NaruThinkingResolution thinking(
            net.thevpc.naru.api.model.NaruThinkingSetting setting) {
        return net.thevpc.naru.api.model.NaruThinkingSupport.setSession(this, setting);
    }

    /**
     * Sets a session environment variable.
     *
     * @param key the environment variable key, must not be null
     * @param value the value to set
     * @return this session for chaining
     */
    NaruSession setSessionEnv(String key, NElement value);

    /**
     * Returns all tasks in this session.
     *
     * @return a list of all tasks, never null
     */
    List<NaruTask> tasks();

    /**
     * Returns live tasks and retained terminated conversation tasks in this activation.
     *
     * @return a list of conversation tasks, never null
     */
    List<NaruTask> conversationTasks();

    /**
     * Reactivates a retained conversation zombie in this live session, preserving its task id and history.
     * The expected version is the task.version() observed by the caller.
     *
     * @param taskId the task ID to reactivate
     * @param expectedVersion the expected version of the task
     * @return the reactivated task
     */
    NaruTask reactivateTask(long taskId, long expectedVersion);

    /**
     * Creates a new task from the given task specification.
     *
     * @param taskBuilder the task specification, must not be null
     * @return the new task
     */
    NaruTask newTask(NaruTaskSpec taskBuilder);

    /**
     * Defines a named spawn policy for this session. Policies are session-scoped and are
     * re-declared by the directive that defines them (typically run from an init script),
     * so they are deliberately not persisted with the session state. Redefining a name
     * replaces it.
     */
    void defineSpawnPolicy(NaruSpawnPolicy policy);

    /**
     * Finds a named spawn policy.
     *
     * @param name the policy name, must not be null
     * @return an optional containing the policy if found, empty otherwise
     */
    NOptional<NaruSpawnPolicy> findSpawnPolicy(String name);

    /**
     * Returns all defined spawn policies, indexed by name.
     *
     * @return a map of spawn policies by name, never null
     */
    Map<String, NaruSpawnPolicy> spawnPolicies();

    /**
     * Resolves a spawn exactly as {@link #newTask(NaruTaskSpec)} would — policy defaults,
     * call-site flags, contract validation and provenance — but without creating a task.
     * This is what {@code /start --explain} uses to print the resolved policy and
     * provenance without spawning.
     * <p>
     * Validation is applied just like a real spawn: an unsatisfied contract still throws,
     * so an explain run reports exactly what the real spawn would reject, alongside the
     * resolved sets and their sources.
     */
    NaruSpawnResolution resolveSpawn(NaruTaskSpec taskBuilder);

    /**
     * Create a task from {@code spec}, start it, and return it.
     * <p>
     * This is the main entry point for embedding. The returned task is its own handle: wait on
     * it, compose it as a future, or give it a completion callback, without the caller having
     * to track the task id or re-look it up. The latter matters because a task is deregistered
     * from the session as soon as it terminates, and stays answerable on its own afterwards.
     * <p>
     * The session must already be running; call {@link #start()} first, or use {@link #run()}
     * to do both in one step. A session stops itself when its last task ends, so a session
     * meant to serve several requests needs one long-lived task holding it open.
     *
     * @param spec what to run, must not be null
     * @return the new task, already started
     * @throws IllegalStateException if the session is not running
     */
    NaruTask run(NaruTaskSpec spec);

    /**
     * Start the session if it is not already running, then run the task it was configured
     * with, and return that task.
     * <p>
     * The one-liner for the common case, where a session exists to run exactly one task:
     * <pre>{@code
     * NaruTask t = agent.newSession()
     *         .task(NaruTaskSpec.of().statements("/return 1+1"))
     *         .build()
     *         .run();
     * t.await();
     * }</pre>
     * Calling it on a session configured without a task, or calling it twice, throws: the
     * configured task is one specific invocation, and silently running again would be a
     * surprising way to lose a result.
     *
     * @return the configured task, already started
     * @throws IllegalStateException if the session has no task configured, or already ran it
     */
    NaruTask run();

    /**
     * Finds a task by its ID.
     *
     * @param tid the task ID to find
     * @return an optional containing the task if found, empty otherwise
     */
    NOptional<NaruTask> findTask(long tid);

    /**
     * Returns the ID of the foreground task.
     *
     * @return the foreground task ID
     */
    long foregroundTaskId();

    /**
     * Sets the foreground task ID.
     *
     * @param taskId the task ID to set as foreground
     * @return this session for chaining
     */
    NaruSession foregroundTaskId(long taskId);

    /**
     * Checks if the session is currently running.
     *
     * @return true if running, false otherwise
     */
    boolean isRunning();

    /**
     * Starts the session.
     *
     * @return this session for chaining
     */
    NaruSession start();

    /**
     * Stops the session.
     *
     * @return this session for chaining
     */
    NaruSession stop();

    /**
     * Waits for the session to complete.
     *
     * @return this session for chaining
     */
    NaruSession waitFor();

    /**
     * Returns the system prompt for this session.
     *
     * @return the system prompt, or empty string if not set
     */
    String systemPrompt();

    /**
     * Sets the system prompt for this session.
     *
     * @param systemPrompt the system prompt to set
     * @return this session for chaining
     */
    NaruSession systemPrompt(String systemPrompt);

    /**
     * Finds task IDs by parent task ID.
     *
     * @param taskId the parent task ID
     * @return an array of child task IDs
     */
    long[] findTaskIdsByParent(long taskId);

    /**
     * Returns the session event log.
     *
     * @return the event log, never null
     */
    NaruSessionEventLog eventLog();

    /**
     * Adds a session listener.
     *
     * @param listener the listener to add, must not be null
     */
    void addSessionListener(NaruSessionListener listener);

    /**
     * Removes a session listener.
     *
     * @param listener the listener to remove, must not be null
     */
    void removeSessionListener(NaruSessionListener listener);

    /**
     * Hands a line of user input to the session, from any thread.
     * <p>
     * This is how a host answers a {@link NaruInputRequest}. A terminal hands over what
     * the readline thread read; a web front end hands over what the browser posted,
     * possibly long after the question was asked and from a different process. The line
     * goes to the foreground task if one is blocked on input, and is treated as a session
     * command otherwise.
     */
    void deliverInput(String line);

    /** Delivers a line plus optional base64 images to the foreground task. */
    default void deliverInput(String line, java.util.List<String> images) {
        deliverInput(line);
    }

    /**
     * Complete {@code rawLine} with the caret at {@code caret}, from plain text, with no terminal
     * and no parsed command line.
     * <p>
     * Delegates to {@link NaruLineCompletion#complete(NaruSession, String, int)}, which stays the
     * entry point for a caller that has a session object but not this one — a completion preview for
     * a project that is not open yet, or a unit test that wants the pure function. Both shapes exist
     * so neither has to reach into the other.
     * <p>
     * It never mutates the session, never touches terminal state, and never blocks longer than one
     * directory listing, which is what lets a Swing host call it on every keystroke.
     */
    default NaruLineCompletion.Result complete(String rawLine, int caret) {
        return NaruLineCompletion.complete(this, rawLine, caret);
    }

    // ── who is asking, and what is still owed ────────────────────────────────
    // A terminal has one foreground and cannot be wrong about it. A host with many tasks on screen
    // needs the engine's answer, not its own guess.

    /**
     * Every input the session is currently waiting on, oldest task first.
     * <p>
     * A terminal can only ever have one — its own foreground. A desktop or web host can have
     * several tasks parked at once, and needs to know which is which before it answers any of
     * them; {@link #deliverInput(String)} cannot express "this one".
     */
    List<NaruPendingInput> pendingInputs();

    /**
     * Answer one parked request by id.
     *
     * @return false when nothing is parked under that id — it was already answered, or the task
     *         moved on, or it belongs to a session the caller is not looking at
     */
    boolean deliverPendingInput(String requestId, String text);

    /**
     * Answer one parked request, recording {@code idempotencyKey} so a retry of the same delivery
     * is recognised rather than applied twice. A browser that posts an answer and loses the
     * response has no way to tell a failed request from a slow one; this is it.
     */
    boolean deliverPendingInput(String requestId, String text, String idempotencyKey);

    /** Answers a parked request with text and optional base64 images. */
    default boolean deliverPendingInput(String requestId, String text,
                                        java.util.List<String> images, String idempotencyKey) {
        return deliverPendingInput(requestId, text, idempotencyKey);
    }

    /**
     * True when the session can be hibernated: it has tasks, every one of them is parked on input,
     * and nothing pinned by a toolset or a tool is still open.
     * <p>
     * A host must ask this rather than try {@code hibernate()} and catch, because the check is not
     * about this session's own state — it is about live resources other owners hold.
     */
    boolean isHibernateEligible();

    /**
     * Save a quiescent session and release its live resources while preserving input-blocked
     * tasks for a later activation. Call only when {@link #isHibernateEligible()} is true.
     */
    void hibernate();

    /**
     * True when the session still has tasks, whether or not any of them can make progress. This is
     * not "is anything running": a session with three parked tasks has live tasks and no work.
     */
    boolean hasLiveTasks();

    // ── usage reporting ──────────────────────────────────────────────────────
    // The core announces provider-reported numbers; what they mean is up to a listener.

    /**
     * Registers a listener for model-call usage and provider rate limits. Notifications are
     * delivered on the thread that made the call, so a listener must not block.
     */
    void addUsageListener(NaruSessionUsageListener listener);

    /**
     * Removes a usage listener.
     *
     * @param listener the listener to remove, must not be null
     */
    void removeUsageListener(NaruSessionUsageListener listener);

    /**
     * Registers a listener for full model call inspection (request and response).
     * Notifications are delivered on the thread that made the call, so a listener
     * must not block.
     *
     * @param listener the listener to add, must not be null
     */
    void addModelCallListener(NaruModelCallListener listener);

    /**
     * Removes a model call listener.
     *
     * @param listener the listener to remove, must not be null
     */
    void removeModelCallListener(NaruModelCallListener listener);

    /**
     * Announces a provider's self-reported rate limits to every
     * {@link NaruSessionUsageListener}. Called by model protocols that receive limit
     * headers; providers that send none never call it. Observers that throw are ignored.
     */
    void reportProviderRateLimits(NaruProviderRateLimitInfo info);

    /**
     * Announces a completed model call to every {@link NaruSessionUsageListener}.
     *
     * <p>The kernel makes its own calls this way, and so must a feature that calls a model
     * outside a task turn -- titling, summarizing, naming a session. Without the seam the
     * choice is worse either way: the feature routes through the conversation and puts
     * off-topic output in the transcript, or it calls the provider quietly and the session's
     * tokens are wrong.
     *
     * <p>{@code labels} carry whatever the caller can say about the call -- a titling call
     * reports {@code purpose=title} -- and the kernel does not interpret them.
     * Observers that throw are ignored.
     */
    void reportModelCallUsage(NaruTask task,
                              NaruModelKey model,
                              long promptTokens,
                              long completionTokens,
                              long cacheWriteTokens,
                              long cacheReadTokens,
                              Map<String, String> labels,
                              NDuration duration);

    /**
     * Announces a completed model call including the reasoning-token breakdown. The default
     * forwards to the older eight-argument form with the breakdown omitted, so callers and
     * sessions that do not know about thinking tokens remain compatible; the value is a
     * subset of {@code completionTokens} and is {@code -1} when unreported.
     */
    default void reportModelCallUsage(NaruTask task,
                                      NaruModelKey model,
                                      long promptTokens,
                                      long completionTokens,
                                      long cacheWriteTokens,
                                      long cacheReadTokens,
                                      long thinkingTokens,
                                      Map<String, String> labels,
                                      NDuration duration) {
        reportModelCallUsage(task, model, promptTokens, completionTokens, cacheWriteTokens,
                cacheReadTokens, labels, duration);
    }

    /**
     * Returns all routines available in this session.
     *
     * @return a list of routine resource info, never null
     */
    List<NaruResourceInfo> routines();

    /**
     * Finds a routine by name or path.
     *
     * @param nameOrPath the routine name or path, must not be null
     * @param task the task context, can be null
     * @param orCreate whether to create the routine if it doesn't exist
     * @return an optional containing the routine if found or created, empty otherwise
     */
    NOptional<NaruRoutine> routine(String nameOrPath, NaruTask task, boolean orCreate);

    /**
     * Returns all session environment variables as a map.
     *
     * @return a map of session environment variables, never null
     */
    Map<String, NElement> sessionEnv();
}
