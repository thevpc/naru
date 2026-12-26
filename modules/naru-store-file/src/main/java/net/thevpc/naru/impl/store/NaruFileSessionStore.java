package net.thevpc.naru.impl.store;

import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.store.*;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.util.NOptional;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The session store, on the filesystem.
 *
 * <p>Layout, and why each piece is shaped the way it is:
 *
 * <pre>
 * .naru/sessions/&lt;uuid&gt;/
 *     session.tson                        metadata, written once per save
 *     tasks/&lt;taskId&gt;/task.tson          skeleton + history ids
 *     tasks/&lt;taskId&gt;/history/&lt;n&gt;.tson  one file per message
 *     routines/&lt;name&gt;.tson
 *     ext/&lt;extension&gt;.tson
 *     .versions/                          version history
 *     audit/                              audit log
 * .naru/local/sessions/&lt;uuid&gt;/        the same tree, for private sessions
 * </pre>
 *
 * <p>The history is one file per message rather than an array in the task for a reason that
 * is easy to miss until you measure: the session is saved after every statement, so an
 * array-in-the-task rewrites the entire conversation once per statement, and a task on its
 * hundredth turn rewrites a hundred turns of history a hundred times. With one file per
 * message, appending costs one new file. The ids in {@code task.tson} are what makes the
 * order recoverable without one file holding the order.
 *
 * <p>Ids are decimal counters in a file named {@code next-id}, monotonic per task, never
 * reused. They are zero-padded to a fixed width so that lexical file order is numeric id
 * order, which is what makes the conversation readable straight off the filesystem. Monotonic matters: an id that came back around would let a stale reference --
 * a reader mid-read, a version manifest written before the message was deleted -- resolve
 * to a <em>different</em> message instead of to nothing. {@code next-id} is never decremented
 * or rolled back.
 */
public class NaruFileSessionStore implements NaruSessionStore {

    /**
     * Names of directories inside a session folder that are bookkeeping, not sessions.
     * Kept explicit rather than a dot-prefix filter so that a user's session can never be
     * hidden by a naming convention.
     */
    private static final Set<String> RESERVED_DIRS = Set.of(".versions", "audit");

    /** Where the global {@code Session N} counter lives, at the store root. */
    private static final String SESSION_COUNTER_FILE = "session-counter";

    /** The shape of a placeholder name, used only to seed a missing counter file. */
    private static final Pattern PLACEHOLDER_SESSION_NAME = Pattern.compile("^Session (\\d+)$");

    /** Test seam: invoked between checkpoint pieces so recovery can be exercised. */
    static volatile java.util.function.Consumer<String> checkpointHook;

    private static void checkpointPoint(String point) {
        java.util.function.Consumer<String> hook = checkpointHook;
        if (hook != null) {
            hook.accept(point);
        }
    }

    private final NaruStoreConfig config;
    private final NPath publicRoot;
    private final NPath privateRoot;
    private final NPath legacyRoot;
    /**
     * Each session folder's write-ahead log, opened (and replayed) the first time this process
     * uses the folder. Shared by every store instance, since each session opens its own: kept
     * per instance, every wake replayed the log the previous turn left, synced file by file.
     */
    private static final Map<java.nio.file.Path, NaruFileJournal> journals = new java.util.concurrent.ConcurrentHashMap<>();
    /** Folders whose log has a sync pending on {@link #SYNC_TIMER}. */
    private static final Set<java.nio.file.Path> syncPending = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Folders whose log has a checkpoint pending on {@link #SYNC_TIMER}. */
    private static final Set<java.nio.file.Path> checkpointPending = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** How long a write may stay unsynced; 0 syncs each write. See {@link #parseSyncPolicy}. */
    private final long syncIntervalMillis;

    /** One daemon thread for every store: a sync is a few milliseconds every so often. */
    private static final java.util.concurrent.ScheduledExecutorService SYNC_TIMER =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "naru-store-sync");
                t.setDaemon(true);
                return t;
            });

    public NaruFileSessionStore(NaruStoreConfig config) {
        this.config = config;
        this.publicRoot = config.storeDir().resolve("sessions");
        this.privateRoot = config.storeDir().resolve("local").resolve("sessions");
        this.legacyRoot = config.storeDir().resolve("local").resolve("snapshot");
        String policy = config.property("sync");
        this.syncIntervalMillis = parseSyncPolicy(policy != null ? policy : System.getProperty("naru.store.sync"));
    }

    /**
     * When a session's writes reach the disk, besides the end of each turn ({@link #sync}).
     * <p>
     * {@code always}: each write. A duration ({@code 200ms}, the default, or {@code 1s}, or a
     * number of milliseconds): at most that long after a write, so a power loss costs at most
     * that much work, however long a turn runs (a routine looping with no model call, say).
     * A crash of the process alone loses nothing either way: the files are written at once.
     */
    static long parseSyncPolicy(String policy) {
        if (policy == null || policy.isBlank()) {
            return 200;
        }
        String p = policy.trim().toLowerCase();
        if (p.equals("always")) {
            return 0;
        }
        try {
            if (p.endsWith("ms")) {
                return Math.max(0, Long.parseLong(p.substring(0, p.length() - 2).trim()));
            }
            if (p.endsWith("s")) {
                return Math.max(0, Long.parseLong(p.substring(0, p.length() - 1).trim()) * 1000);
            }
            return Math.max(0, Long.parseLong(p));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("naru.store.sync: expected 'always' or a duration such as 200ms, got '"
                    + policy + "'");
        }
    }

    // ---------------------------------------------------------------- write-ahead log

    /** Forgets every open log, as a new process starts; for tests that play a restart. */
    static void forgetOpenJournals() {
        journals.clear();
        syncPending.clear();
    }

    /** The session folder {@code target} is in, or {@code null} when it is in none. */
    private java.nio.file.Path sessionFolderOf(java.nio.file.Path target) {
        for (NPath root : List.of(privateRoot, publicRoot, legacyRoot)) {
            java.nio.file.Path r = NaruFileIo.path(root);
            if (target.startsWith(r) && target.getNameCount() > r.getNameCount() + 1) {
                return r.resolve(r.relativize(target).getName(0));
            }
        }
        return null;
    }

    private NaruFileJournal journalOf(java.nio.file.Path sessionFolder) {
        return journals.computeIfAbsent(sessionFolder, NaruFileJournal::open);
    }

    /** Writes a file of a session through its log, syncing as the policy says. */
    private void writeSessionFile(NPath target, String content) throws IOException {
        java.nio.file.Path t = NaruFileIo.path(target);
        java.nio.file.Path folder = sessionFolderOf(t);
        if (folder == null) {
            NaruFileIo.writeAtomic(target, content);
            return;
        }
        NaruFileJournal journal = journalOf(folder);
        journal.write(t, content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        afterWrite(folder, journal);
    }

    private void deleteSessionFile(NPath target) throws IOException {
        java.nio.file.Path t = NaruFileIo.path(target);
        java.nio.file.Path folder = sessionFolderOf(t);
        if (folder == null) {
            NaruFileIo.deleteIfExists(target);
            return;
        }
        NaruFileJournal journal = journalOf(folder);
        journal.delete(t);
        afterWrite(folder, journal);
    }

    private void deleteSessionFileQuietly(NPath target) {
        try {
            deleteSessionFile(target);
        } catch (IOException | RuntimeException ignored) {
            // an unreferenced file left behind is harmless; failing the save over it is not
        }
    }

    private void afterWrite(java.nio.file.Path folder, NaruFileJournal journal) throws IOException {
        if (syncIntervalMillis == 0) {
            journal.sync();
            checkpointLater(folder, journal);
            return;
        }
        if (syncPending.add(folder)) {
            SYNC_TIMER.schedule(() -> {
                syncPending.remove(folder);
                try {
                    journal.sync();
                    checkpointLater(folder, journal);
                } catch (IOException | RuntimeException ignored) {
                    // the next sync (a turn end, the next write) tries again; the log keeps
                    // the records until one succeeds
                }
            }, syncIntervalMillis, java.util.concurrent.TimeUnit.MILLISECONDS);
        }
    }

    /**
     * Checkpoints a log that grew past its size, on the sync thread: it syncs every file the
     * log covers, which the turn that crossed the size used to wait for.
     */
    private static void checkpointLater(java.nio.file.Path folder, NaruFileJournal journal) {
        if (journal.wantsCheckpoint() && checkpointPending.add(folder)) {
            SYNC_TIMER.execute(() -> {
                checkpointPending.remove(folder);
                try {
                    journal.checkpoint();
                } catch (IOException | RuntimeException ignored) {
                    // the log keeps its records; the next checkpoint, or a replay, makes them good
                }
            });
        }
    }

    /** Replays what a previous process left in a session's log, before anything reads it. */
    private void recoverJournal(NPath sessionDir) {
        java.nio.file.Path folder = NaruFileIo.path(sessionDir);
        if (!journals.containsKey(folder)
                && (java.nio.file.Files.isRegularFile(folder.resolve(NaruFileJournal.FILE_NAME))
                || java.nio.file.Files.isRegularFile(folder.resolve(NaruFileJournal.OLD_FILE_NAME)))) {
            journalOf(folder);
        }
    }

    /** Syncs the files a session's log covers and empties it; the log stays open. */
    private void checkpointJournal(NPath sessionDir) throws IOException {
        java.nio.file.Path folder = NaruFileIo.path(sessionDir);
        recoverJournal(sessionDir);
        NaruFileJournal journal = journals.get(folder);
        if (journal != null) {
            journal.checkpoint();
        }
    }

    /**
     * Checkpoints and drops a session's log, before its folder is moved or deleted outside
     * of it: a replay must never write back what such a change removed.
     */
    private void forgetJournal(NPath sessionDir) throws IOException {
        checkpointJournal(sessionDir);
        journals.remove(NaruFileIo.path(sessionDir));
    }

    @Override
    public void sync(String uuid, NaruSessionScope scope) {
        NaruFileJournal journal = journals.get(NaruFileIo.path(rootOf(scope).resolve(uuid)));
        if (journal != null) {
            try {
                journal.sync();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            checkpointLater(NaruFileIo.path(rootOf(scope).resolve(uuid)), journal);
        }
    }

    public NaruStoreConfig config() {
        return config;
    }

    // ---------------------------------------------------------------- catalog

    NPath rootOf(NaruSessionScope scope) {
        return scope == NaruSessionScope.PUBLIC ? publicRoot : privateRoot;
    }

    /**
     * The directory a session's state lives in, if it lives anywhere.
     *
     * <p>Private is checked first, deliberately. A uuid exists in at most one scope, and
     * preferring private means an interrupted move -- where both exist -- resolves to the
     * state the user did not mean to share.
     */
    public NPath sessionDir(String uuid) {
        return scopeOf(uuid).map(scope -> rootOf(scope).resolve(uuid)).orNull();
    }

    private NPath requireDir(String uuid, NaruSessionScope scope) {
        NPath dir = rootOf(scope).resolve(uuid);
        // a writer reads what it is about to change (the next id, the existing messages, the
        // skeleton), so replay the log before it can read a state the crash left behind
        recoverJournal(dir);
        if (!NaruFileIo.isDirectory(dir)) {
            throw new IllegalArgumentException("no session " + uuid + " in scope " + scope);
        }
        return dir;
    }

    @Override
    public List<NaruSessionRef> list(NaruSessionScope scope) {
        List<NaruSessionRef> out = new ArrayList<>();
        for (NPath dir : NaruFileIo.children(rootOf(scope))) {
            NaruSessionRef ref = describe(dir, scope);
            if (ref != null) {
                out.add(ref);
            }
        }
        out.sort(Comparator
                .comparing((NaruSessionRef r) -> r.modificationInstant(),
                        Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(r -> r.uuid()));
        return out;
    }

    @Override
    public List<NaruSessionRef> list() {
        List<NaruSessionRef> out = new ArrayList<>(list(NaruSessionScope.PRIVATE));
        out.addAll(list(NaruSessionScope.PUBLIC));
        out.sort(Comparator
                .comparing((NaruSessionRef r) -> r.modificationInstant(),
                        Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(r -> r.uuid()));
        return out;
    }

    /**
     * Describes a session folder, or null if it is not one.
     *
     * <p>Counts tasks and messages from the filesystem rather than from any recorded
     * summary: a summary would have to be kept correct, and the filesystem is the thing
     * that is actually there. The cost is a directory listing per session, which is what a
     * listing is for.
     */
    private NaruSessionRef describe(NPath dir, NaruSessionScope scope) {
        if (!NaruFileIo.isDirectory(dir)) {
            return null;
        }
        String name = dir.name();
        if (RESERVED_DIRS.contains(name) || name.startsWith(".")) {
            return null;
        }
        NPath meta = dir.resolve("session.tson");
        try {
            recoverJournal(dir);
            if (!NaruFileIo.isFile(meta)) {
                return null;
            }
            NElement e = NaruContentAddressedStore.parse(NaruFileIo.readString(meta));
            NObjectElement o = e.asObject().get();
            int taskCount = 0;
            int messageCount = 0;
            for (NPath taskDir : NaruFileIo.children(dir.resolve("tasks"))) {
                if (NaruFileIo.isDirectory(taskDir)) {
                    taskCount++;
                    // only the message files: the history directory also holds next-id,
                    // which is a counter and not something anyone said
                    messageCount += sortedHistoryFiles(taskDir.resolve("history")).size();
                }
            }
            return new NaruSessionRef(
                    o.getStringValue("uuid").orElse(name),
                    o.getStringValue("name").orNull(),
                    scope,
                    o.getInstantValue("creationDate").orNull(),
                    o.getInstantValue("modificationDate").orNull(),
                    taskCount, messageCount);
        } catch (Exception e) {
            // one unreadable session must not make /session list unusable for the rest
            return null;
        }
    }

    @Override
    public NOptional<String> findUuid(String uuidOrNameOrIndex) {
        if (uuidOrNameOrIndex == null || uuidOrNameOrIndex.isBlank()) {
            return NOptional.ofEmpty();
        }
        String key = uuidOrNameOrIndex.trim();
        List<NaruSessionRef> all = list();
        for (NaruSessionRef r : all) {
            if (key.equals(r.uuid())) {
                return NOptional.of(r.uuid());
            }
        }
        for (NaruSessionRef r : all) {
            if (r.name() != null && r.name().equalsIgnoreCase(key)) {
                return NOptional.of(r.uuid());
            }
        }
        try {
            int index = Integer.parseInt(key);
            if (index >= 1 && index <= all.size()) {
                return NOptional.of(all.get(index - 1).uuid());
            }
        } catch (NumberFormatException ignored) {
            // not an index; nothing more to try
        }
        return NOptional.ofEmpty();
    }

    @Override
    public NOptional<NaruSessionScope> scopeOf(String uuid) {
        if (exists(uuid, NaruSessionScope.PRIVATE)) {
            return NOptional.of(NaruSessionScope.PRIVATE);
        }
        if (exists(uuid, NaruSessionScope.PUBLIC)) {
            return NOptional.of(NaruSessionScope.PUBLIC);
        }
        return NOptional.ofEmpty();
    }

    @Override
    public boolean exists(String uuid, NaruSessionScope scope) {
        NPath dir = rootOf(scope).resolve(uuid);
        recoverJournal(dir);
        return NaruFileIo.isFile(dir.resolve("session.tson"));
    }

    // ---------------------------------------------------------------- metadata

    @Override
    public void create(NaruSessionData data, NaruSessionScope scope) {
        if (!createIfAbsent(data, scope)) {
            throw new IllegalStateException("session already exists: " + data.uuid());
        }
    }

    /**
     * The number is global, not per project, so it lives at the store root rather than
     * inside any session folder — moving a session between projects must not change its
     * placeholder or let a second session claim the same {@code Session N}.
     * <p>
     * Written atomically but not synced: every new session takes a number under this one
     * lock, and two disk syncs each made a burst of new conversations wait in line (seconds,
     * with hundreds). A power loss can roll the counter back, so a later session may reuse a
     * placeholder name; sessions are told apart by uuid, never by this.
     */
    @Override
    public long nextSessionNumber() {
        NPath root = config.storeDir();
        return withMetadataLock(root, () -> {
            NPath counter = root.resolve(SESSION_COUNTER_FILE);
            long next = readSessionCounter(counter) + 1;
            try {
                NaruFileIo.writeAtomicBytes(counter, Long.toString(next).getBytes(java.nio.charset.StandardCharsets.UTF_8), false);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return next;
        });
    }

    /**
     * The counter as it currently stands. A missing or unreadable file is seeded from the
     * highest {@code Session N} already on disk, so a store created before counters existed
     * — or one whose counter was lost — resumes above the names in use rather than colliding
     * with them. Never decremented, and numbers are never reclaimed from a deleted session.
     */
    private long readSessionCounter(NPath counter) {
        if (NaruFileIo.isFile(counter)) {
            try {
                return Math.max(0, Long.parseLong(NaruFileIo.readString(counter).trim()));
            } catch (Exception ignored) {
                // fall through to the scan below
            }
        }
        long max = 0;
        for (NaruSessionSummary s : headerRows()) {
            String name = s.name();
            if (name == null) {
                continue;
            }
            Matcher m = PLACEHOLDER_SESSION_NAME.matcher(name);
            if (m.matches()) {
                try {
                    max = Math.max(max, Long.parseLong(m.group(1)));
                } catch (NumberFormatException ignored) {
                    // a name too large for a long cannot be one this store handed out
                }
            }
        }
        return max;
    }

    @Override
    public boolean createIfAbsent(NaruSessionData data, NaruSessionScope scope) {
        NPath dir = rootOf(scope).resolve(data.uuid());
        return withMetadataLock(dir, () -> {
            recoverJournal(dir);
            if (NaruFileIo.isFile(dir.resolve("session.tson"))) return false;
            NaruFileIo.mkdirs(dir);
            writeSessionData(dir, data);
            return true;
        });
    }

    @Override
    public NOptional<NaruSessionData> loadData(String uuid, NaruSessionScope scope) {
        recoverJournal(rootOf(scope).resolve(uuid));
        NPath meta = rootOf(scope).resolve(uuid).resolve("session.tson");
        if (!NaruFileIo.isFile(meta)) {
            return NOptional.ofEmpty();
        }
        return NOptional.of(NaruSessionData.of(read(meta)));
    }

    @Override
    public void saveData(NaruSessionData data, NaruSessionScope scope) {
        NPath dir = requireDir(data.uuid(), scope);
        withMetadataLock(dir, () -> {
            writeSessionData(dir, data);
            return null;
        });
    }

    @Override
    public long compareAndSetData(NaruSessionData data, NaruSessionScope scope, long expectedVersion) {
        NPath dir = requireDir(data.uuid(), scope);
        return withMetadataLock(dir, () -> {
            recoverJournal(dir);
            NaruSessionData current = NaruSessionData.of(read(dir.resolve("session.tson")));
            if (current.version() != expectedVersion) {
                throw new NaruSessionConflictException(data.uuid(), expectedVersion, current.version());
            }
            data.version(expectedVersion + 1);
            writeSessionData(dir, data);
            return data.version();
        });
    }

    // ---------------------------------------------------------------- project-aware queries

    /**
     * One pass over the session headers, no task/message counting: a listing of the tree
     * pays for metadata only. Corrupt headers are skipped with a warning, exactly like
     * {@link #list} skips a corrupt folder — one bad file must not break the tree.
     *
     * <p>v1 cost note: this is an O(all sessions) directory scan per page; keyset
     * pagination saves the caller from loading everything, not the store from looking at
     * every header once.
     */
    @Override
    public NaruPage<NaruSessionSummary> findByQuery(NaruSessionQuery query) {
        final NaruSessionQuery q = query == null ? NaruSessionQuery.first() : query;
        if (q.sort() != NaruSessionSort.UPDATED_DESC) {
            throw new net.thevpc.nuts.util.NIllegalArgumentException(
                    net.thevpc.nuts.text.NMsg.ofC("unsupported session sort: %s", q.sort()));
        }
        List<NaruSessionSummary> rows = headerRows();
        rows.removeIf(s -> !q.projectFilter().matches(s.projectId()) || !q.user().matches(s.user()));
        rows.sort(java.util.Comparator.comparing(
                (NaruSessionSummary s) -> NaruPageCursor.instantKey(s.modificationInstant())).reversed()
                .thenComparing(NaruSessionSummary::uuid));
        String[] cursor = NaruPageCursor.decode(q.cursor(), NaruSessionSort.UPDATED_DESC.name());
        if (cursor != null) {
            rows.removeIf(s -> !NaruPageCursor.isAfter(NaruPageCursor.instantKey(s.modificationInstant()),
                    s.uuid(), cursor, true));
        }
        List<NaruSessionSummary> items = rows.size() <= q.limit()
                ? new ArrayList<>(rows) : new ArrayList<>(rows.subList(0, q.limit()));
        String next = rows.size() > q.limit() && !items.isEmpty()
                ? NaruPageCursor.encode(NaruSessionSort.UPDATED_DESC.name(),
                NaruPageCursor.instantKey(items.get(items.size() - 1).modificationInstant()),
                items.get(items.size() - 1).uuid())
                : null;
        return new NaruPage<>(items, next);
    }

    @Override
    public NaruProjectSessionCounts countByProject() {
        java.util.Map<String, Long> counts = new java.util.HashMap<>();
        long none = 0;
        for (NaruSessionSummary s : headerRows()) {
            if (s.projectId() == null) none++;
            else counts.merge(s.projectId(), 1L, Long::sum);
        }
        return new NaruProjectSessionCounts(counts, none);
    }

    /** Every readable header in both scopes, parsed once, no task or message counting. */
    private List<NaruSessionSummary> headerRows() {
        List<NaruSessionSummary> out = new ArrayList<>();
        for (NaruSessionScope scope : NaruSessionScope.values()) {
            for (NPath dir : NaruFileIo.children(rootOf(scope))) {
                String name = dir.name();
                if (name == null || RESERVED_DIRS.contains(name) || name.startsWith(".")) {
                    continue;
                }
                NPath meta = dir.resolve("session.tson");
                try {
                    recoverJournal(dir);
                    if (!NaruFileIo.isFile(meta)) {
                        continue;
                    }
                    out.add(NaruSessionSummary.of(NaruSessionData.of(read(meta)), scope));
                } catch (Exception e) {
                    net.thevpc.nuts.io.NErr.println(net.thevpc.nuts.text.NMsg.ofC(
                            "naru session store: skipping unreadable session header %s: %s",
                            meta, String.valueOf(e.getMessage())));
                }
            }
        }
        return out;
    }

    /**
     * Reassigns the project id by rewriting only the header keys it owns. The element is
     * rebuilt from the pairs it already had — so anything a future reader wrote that this
     * store does not know about survives — and the swap happens under the same metadata
     * lock as {@link #compareAndSetData}, with the same version check.
     */
    @Override
    public NaruSessionData reassignProject(String uuid, NaruSessionScope scope,
                                           long expectedVersion, String projectIdOrNull) {
        NPath dir = requireDir(uuid, scope);
        return withMetadataLock(dir, () -> {
            recoverJournal(dir);
            NElement element;
            try {
                element = NaruContentAddressedStore.parse(NaruFileIo.readString(dir.resolve("session.tson")));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            NObjectElement o = element.asObject().get();
            long current = o.getLongValue("version").orElse(0L);
            if (current != expectedVersion) {
                throw new NaruSessionConflictException(uuid, expectedVersion, current);
            }
            NObjectElementBuilder rebuilt = NObjectElementBuilder.of();
            for (NElement child : o.children()) {
                if (child.isNamedPair()) {
                    String key = child.asPair().get().key().asStringValue().orNull();
                    if ("projectId".equals(key) || "version".equals(key)) {
                        continue;
                    }
                    rebuilt.add(child.asPair().get());
                }
            }
            String projectId = projectIdOrNull == null || projectIdOrNull.trim().isEmpty()
                    ? null : projectIdOrNull.trim();
            if (projectId != null) {
                rebuilt.set("projectId", projectId);
            }
            rebuilt.set("version", expectedVersion + 1);
            try {
                writeSessionFile(dir.resolve("session.tson"), pretty(rebuilt.build()));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return NaruSessionData.of(rebuilt.build());
        });
    }

    /** One monitor per folder: a JVM may not hold two file locks on one file at once. */
    private static final Map<java.nio.file.Path, Object> METADATA_MONITORS = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Cross-process metadata lock: the file lock keeps other processes out, the folder's own
     * monitor keeps this JVM's threads from overlapping on it. It used to be one monitor for
     * the whole JVM, so every session's metadata write waited on every other's.
     */
    private static <T> T withMetadataLock(NPath dir, java.util.function.Supplier<T> action) {
        Object monitor = METADATA_MONITORS.computeIfAbsent(NaruFileIo.path(dir), x -> new Object());
        synchronized (monitor) {
            return withFileLock(dir, action);
        }
    }

    private static <T> T withFileLock(NPath dir, java.util.function.Supplier<T> action) {
        try {
            NaruFileIo.mkdirs(dir);
            java.nio.file.Path lockPath = NaruFileIo.path(dir.resolve(".metadata.lock"));
            try (java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(lockPath,
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE);
                 java.nio.channels.FileLock ignored = channel.lock()) {
                return action.get();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void writeSessionData(NPath dir, NaruSessionData data) {
        try {
            writeSessionFile(dir.resolve("session.tson"), pretty(data.toElement()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ---------------------------------------------------------------- tasks

    private NPath taskDir(NPath sessionDir, long taskId) {
        return sessionDir.resolve("tasks").resolve(Long.toString(taskId));
    }

    private static NPath messageMetaFile(NPath taskDir) {
        return taskDir.resolve("message-meta.tson");
    }

    private NaruMessageStoreState loadMessageMeta(NPath taskDir) {
        NPath f = messageMetaFile(taskDir);
        if (!NaruFileIo.isFile(f)) {
            return new NaruMessageStoreState();
        }
        try {
            return NaruMessageStoreState.of(read(f));
        } catch (RuntimeException e) {
            return new NaruMessageStoreState();
        }
    }

    private void saveMessageMeta(NPath taskDir, NaruMessageStoreState state) {
        try {
            writeSessionFile(messageMetaFile(taskDir), pretty(state.toElement()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void recordCreatedMeta(NPath taskDir, java.util.Set<String> before, java.util.List<String> afterIds) {
        NaruMessageStoreState meta = loadMessageMeta(taskDir);
        boolean changed = false;
        Instant now = Instant.now();
        long nextSeq = meta.nextSequence(afterIds);
        for (String id : afterIds) {
            if (!before.contains(id) && meta.storedSequence(id) == null) {
                meta.recordCreated(id, now, nextSeq++);
                changed = true;
            }
        }
        if (changed) {
            saveMessageMeta(taskDir, meta);
        }
    }

    private void pruneRemovedMeta(NPath taskDir, java.util.Set<String> before, java.util.List<String> afterIds) {
        NaruMessageStoreState meta = loadMessageMeta(taskDir);
        boolean changed = false;
        java.util.Set<String> after = new LinkedHashSet<>(afterIds);
        for (String old : before) {
            if (!after.contains(old)) {
                meta.remove(old);
                changed = true;
            }
        }
        if (changed) {
            saveMessageMeta(taskDir, meta);
        }
    }

    @Override
    public NElement loadMessageStoreState(String uuid, NaruSessionScope scope, long taskId) {
        recoverJournal(rootOf(scope).resolve(uuid));
        NPath dir = taskDir(rootOf(scope).resolve(uuid), taskId);
        NPath f = messageMetaFile(dir);
        return NaruFileIo.isFile(f) ? read(f) : null;
    }

    @Override
    public void saveMessageStoreState(String uuid, NaruSessionScope scope, long taskId, NElement state) {
        recoverJournal(rootOf(scope).resolve(uuid));
        NPath dir = taskDir(requireDir(uuid, scope), taskId);
        if (state == null) {
            try {
                deleteSessionFile(messageMetaFile(dir));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return;
        }
        try {
            writeSessionFile(messageMetaFile(dir), pretty(state));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void saveTask(String uuid, NaruSessionScope scope, NaruTaskState task) {
        saveTaskAndGetHistoryIds(uuid, scope, task);
    }

    @Override
    public void saveTaskSkeleton(String uuid, NaruSessionScope scope, NaruTaskState task) {
        NPath dir = taskDir(requireDir(uuid, scope), task.id());
        NaruFileIo.mkdirs(dir);
        commitHistory(dir, task.skeleton(), new HistoryWrite(task.historyIds(), List.of()));
    }

    @Override
    public List<String> saveTaskAndGetHistoryIds(String uuid, NaruSessionScope scope, NaruTaskState task) {
        NPath sessionDir = requireDir(uuid, scope);
        NPath dir = taskDir(sessionDir, task.id());
        NaruFileIo.mkdirs(dir);
        Set<String> before = referencedHistoryIds(dir);
        // messages first: the skeleton names them, and a skeleton must never name a message
        // that is not there yet
        HistoryWrite write = writeHistory(dir, task.history());
        recordCreatedMeta(dir, before, write.ids());
        pruneRemovedMeta(dir, before, write.ids());
        checkpointPoint("saveTask:before-skeleton");
        commitHistory(dir, task.skeleton(), write);
        return List.copyOf(write.ids());
    }

    /**
     * Writes the new messages only: the stored ones keep their files, untouched and unread.
     * <p>
     * {@link #saveTaskAndGetHistoryIds} reads and hashes every stored message to reconcile
     * by content, which made each message of a turn cost the whole conversation. The order is
     * the same: messages, then the counter, then the skeleton naming them, so a crash never
     * leaves the skeleton naming a file that is not there.
     */
    @Override
    public List<String> appendHistory(String uuid, NaruSessionScope scope, long taskId, NElement skeleton,
                                      List<String> storedIds, List<NaruMessage> appended) {
        NPath dir = taskDir(requireDir(uuid, scope), taskId);
        NPath historyDir = dir.resolve("history");
        NaruFileIo.mkdirs(historyDir);
        Set<String> before = referencedHistoryIds(dir);
        long next = nextId(historyDir);
        List<String> ids = new ArrayList<>(storedIds.size() + appended.size());
        ids.addAll(storedIds);
        List<String> created = new ArrayList<>();
        try {
            for (NaruMessage message : appended) {
                String id = idOf(next++);
                writeSessionFile(historyFile(historyDir, id), pretty(message.toElement()));
                ids.add(id);
                created.add(id);
            }
            writeSessionFile(historyDir.resolve("next-id"), Long.toString(next));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        checkpointPoint("append:after-messages");
        recordCreatedMeta(dir, before, ids);
        checkpointPoint("append:before-skeleton");
        commitHistory(dir, skeleton, new HistoryWrite(ids, List.of()));
        return ids;
    }

    private static NElement withHistoryIds(NElement skeleton, List<String> ids) {
        NObjectElementBuilder b = NObjectElementBuilder.of();
        for (NElement child : skeleton.asObject().get().children()) {
            if (child.isNamedPair()) {
                b.add(child.asPair().get());
            }
        }
        net.thevpc.nuts.elem.NArrayElementBuilder a = net.thevpc.nuts.elem.NArrayElementBuilder.of();
        for (String id : ids) {
            a.add(NElement.ofString(id));
        }
        b.set("history", a.build());
        return b.build();
    }

    @Override
    public NOptional<NaruTaskState> loadTask(String uuid, NaruSessionScope scope, long taskId) {
        recoverJournal(rootOf(scope).resolve(uuid));
        NPath sessionDir = rootOf(scope).resolve(uuid);
        if (!NaruFileIo.isDirectory(sessionDir)) {
            return NOptional.ofEmpty();
        }
        NPath taskFile = taskDir(sessionDir, taskId).resolve("task.tson");
        if (!NaruFileIo.isFile(taskFile)) {
            return NOptional.ofEmpty();
        }
        NElement element = read(taskFile);
        return NOptional.of(NaruTaskState.ofStored(taskId, element,
                readHistory(taskDir(sessionDir, taskId), element.asObject().get())));
    }

    @Override
    public NOptional<NaruTaskState> loadTaskSkeleton(String uuid, NaruSessionScope scope, long taskId) {
        recoverJournal(rootOf(scope).resolve(uuid));
        NPath taskFile = taskDir(rootOf(scope).resolve(uuid), taskId).resolve("task.tson");
        if (!NaruFileIo.isFile(taskFile)) return NOptional.ofEmpty();
        NElement element = read(taskFile);
        NElement history = element.asObject().get().get("history").orNull();
        // Old layouts stored inline message bodies. Keep their existing migration/read path.
        if (history != null && history.isAnyArray()) {
            for (NElement item : history.asArray().get()) {
                if (!item.isString()) return loadTask(uuid, scope, taskId);
            }
        }
        return NOptional.of(NaruTaskState.ofStored(taskId, element, List.of()));
    }

    @Override
    public NaruMessagePage queryMessages(String uuid, NaruSessionScope scope, long taskId,
                                          NaruMessageQuery query) {
        recoverJournal(rootOf(scope).resolve(uuid));
        NPath taskDir = taskDir(rootOf(scope).resolve(uuid), taskId);
        NPath taskFile = taskDir.resolve("task.tson");
        if (!NaruFileIo.isFile(taskFile)) return new NaruMessagePage(List.of(), null, null, false);
        NElement task = read(taskFile);
        NElement history = task.asObject().get().get("history").orNull();
        // Legacy inline histories need their existing migration read path.
        if (history != null && history.isAnyArray()) {
            for (NElement item : history.asArray().get()) if (!item.isString()) {
                return NaruSessionStore.super.queryMessages(uuid, scope, taskId, query);
            }
        }
        List<String> ids = new ArrayList<>();
        if (history != null && history.isAnyArray()) {
            for (NElement item : history.asArray().get()) {
                String id = item.asStringValue().orNull();
                if (id != null) ids.add(id);
            }
        }
        NaruMessageStoreState meta = loadMessageMeta(taskDir);
        boolean backward = query.direction() == NaruMessageQueryDirection.BACKWARD;
        int step = backward ? -1 : 1;
        int startIndex = backward ? ids.size() - 1 : 0;
        int cursorIndex = -1;
        if (query.cursor() != null) {
            cursorIndex = ids.indexOf(query.cursor());
            if (cursorIndex >= 0) {
                startIndex = cursorIndex + step;
            }
        }
        long fallbackSeq = query.cursor() == null ? Long.MIN_VALUE : meta.sequenceFor(query.cursor());
        List<NaruStoredMessage> selected = new ArrayList<>();
        NPath historyDir = taskDir.resolve("history");
        boolean more = false;
        for (int i = startIndex; i >= 0 && i < ids.size(); i += step) {
            String id = ids.get(i);
            long sequence = meta.sequenceFor(id);
            if (query.cursor() != null && cursorIndex < 0) {
                if (!backward ? sequence <= fallbackSeq : sequence >= fallbackSeq) continue;
            }
            NPath file = historyFile(historyDir, id);
            if (!NaruFileIo.isFile(file)) continue;
            NaruMessage message = NaruMessage.of(read(file));
            if (message == null) continue;
            if (!query.roles().isEmpty() && !query.roles().contains(message.getRole())) continue;
            Instant createdAt = meta.createdAt(id);
            if (!query.acceptsInstant(createdAt)) continue;
            if (selected.size() == query.limit()) { more = true; break; }
            selected.add(new NaruStoredMessage(id, sequence, message, createdAt));
        }
        String next = more && !selected.isEmpty() ? selected.get(selected.size() - 1).id() : null;
        String previous = selected.isEmpty() ? null : selected.get(0).id();
        return new NaruMessagePage(selected, next, previous, more);
    }

    private static long messageSequence(String id) {
        return NaruMessageStoreState.defaultSequence(id);
    }

    @Override
    public List<Long> taskIds(String uuid, NaruSessionScope scope) {
        recoverJournal(rootOf(scope).resolve(uuid));
        List<Long> ids = new ArrayList<>();
        for (NPath dir : NaruFileIo.children(rootOf(scope).resolve(uuid).resolve("tasks"))) {
            if (NaruFileIo.isDirectory(dir)) {
                try {
                    ids.add(Long.parseLong(dir.name()));
                } catch (NumberFormatException ignored) {
                    // not a task id; a stray directory is not a task
                }
            }
        }
        ids.sort(Comparator.naturalOrder());
        return ids;
    }

    @Override
    public void deleteTask(String uuid, NaruSessionScope scope, long taskId) {
        NPath dir = taskDir(rootOf(scope).resolve(uuid), taskId);
        try {
            checkpointJournal(rootOf(scope).resolve(uuid));
            NaruFileIo.deleteTreeIfExists(dir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ---------------------------------------------------------------- history

    /**
     * Reads a task's messages, in the order the skeleton gives.
     *
     * <p>The order is the skeleton's, not the filesystem's. A conversation can be reordered
     * without any file changing -- a message edited in place moves from last to first, say
     * -- and then the file names are no longer the conversation. The skeleton is the only
     * thing that knows the order.
     *
     * <p>Two shapes are accepted. A skeleton whose {@code history} holds ids names files in
     * {@code history/}, which is what this store writes. A skeleton whose {@code history}
     * holds the messages themselves is a task written by an older version, where every
     * message lived inside {@code task.tson}; those are read in place. Without that second
     * case every session saved before the split would load as an empty conversation, which
     * is indistinguishable from a task that never said anything.
     */
    private List<NaruMessage> readHistory(NPath taskDir, NObjectElement skeleton) {
        List<NaruMessage> out = new ArrayList<>();
        NElement ids = skeleton.get("history").orNull();
        if (ids == null || !ids.isListContainer()) {
            return out;
        }
        for (NElement entry : ids.asListContainer().get().asArray().get()) {
            String name = entry.asStringValue().orNull();
            if (name == null) {
                // an inline message from an older layout, not a reference to a file
                try {
                    out.add(NaruMessage.of(entry));
                } catch (Exception ignored) {
                    // a corrupt message is skipped, not faked: a placeholder would be
                    // indistinguishable from something the model actually said
                }
                continue;
            }
            NPath f = historyFile(taskDir.resolve("history"), name);
            if (!NaruFileIo.isFile(f)) {
                continue;
            }
            try {
                out.add(NaruMessage.of(read(f)));
            } catch (Exception ignored) {
                // same as above: skipping is honest, substituting is not
            }
        }
        return out;
    }

    /**
     * The ids a skeleton names, in order. Used to find files no longer referenced.
     */
    private static Set<String> referencedHistoryIds(NPath taskDir) {
        Set<String> out = new LinkedHashSet<>();
        NPath meta = taskDir.resolve("task.tson");
        if (!NaruFileIo.isFile(meta)) {
            return out;
        }
        try {
            NElement ids = NaruContentAddressedStore.parse(readText(meta))
                    .asObject().get().get("history").orNull();
            if (ids != null && ids.isListContainer()) {
                for (NElement id : ids.asListContainer().get().asArray().get()) {
                    id.asStringValue().ifPresent(out::add);
                }
            }
        } catch (Exception ignored) {
            // an unreadable skeleton means nothing can be said about what is referenced,
            // and deleting on that basis would lose the conversation
        }
        return out;
    }

    /**
     * The message files in a {@code history} directory, in id order.
     *
     * <p>Takes the history directory itself rather than the task directory: every caller
     * already has one in hand, and resolving {@code history} again from there would look
     * in {@code history/history}, quietly find nothing, and turn reuse and deletion into
     * no-ops that look like they work.
     */
    private static List<NPath> sortedHistoryFiles(NPath historyDir) {
        List<NPath> files = new ArrayList<>();
        for (NPath f : NaruFileIo.children(historyDir)) {
            if (NaruFileIo.isFile(f) && f.name().endsWith(".tson")) {
                files.add(f);
            }
        }
        files.sort(Comparator.comparing(NPath::name));
        return files;
    }

    /**
     * Writes messages as {@code <id>.tson}, reusing files whose content already matches.
     *
     * <p>Reuse is what keeps appending cheap, and matching is by content hash rather than
     * by name: the caller knows what the conversation is, not which files back it.
     *
     * <p>Nothing is deleted here. Files that are no longer part of the conversation are
     * returned instead, to be removed by {@link #commitHistory} once the skeleton naming
     * the survivors is safely on disk. Deleting first would mean a crash leaves a skeleton
     * pointing at messages that are already gone.
     *
     * <p>Ids are reused in order, so identical messages stay distinct: a conversation with
     * the same sentence twice keeps two files, in the two places it was said.
     */
    private HistoryWrite writeHistory(NPath taskDir, List<NaruMessage> messages) {
        NPath historyDir = taskDir.resolve("history");
        NaruFileIo.mkdirs(historyDir);
        Map<String, Deque<String>> byHash = indexExisting(historyDir);
        long nextId = nextId(historyDir);
        Set<String> written = new LinkedHashSet<>();
        List<String> ids = new ArrayList<>(messages.size());
        for (NaruMessage message : messages) {
            NElement element = message.toElement();
            String hash = NaruContentAddressedStore.hashOf(element);
            Deque<String> candidates = byHash.get(hash);
            String id;
            if (candidates != null && !candidates.isEmpty()) {
                id = candidates.poll();
            } else {
                id = idOf(nextId++);
                NaruFileIo.mkdirs(historyDir);
                try {
                    writeSessionFile(historyFile(historyDir, id), pretty(element));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
            written.add(id);
            ids.add(id);
        }
        try {
            writeSessionFile(historyDir.resolve("next-id"), Long.toString(nextId));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<String> stale = new ArrayList<>();
        for (NPath f : sortedHistoryFiles(historyDir)) {
            String id = f.name().substring(0, f.name().length() - 5);
            if (!written.contains(id)) {
                stale.add(id);
            }
        }
        return new HistoryWrite(ids, stale);
    }

    /**
     * Commits a skeleton naming {@code ids}, then removes the messages it does not name.
     *
     * <p>Skeleton first, deletion second, always. The reverse order would let a crash
     * between the two destroy part of the conversation; this order can only ever leave a
     * file nobody references, which {@link #writeHistory} collects on the next save.
     */
    private void commitHistory(NPath taskDir, NElement skeleton, HistoryWrite write) {
        try {
            writeSessionFile(taskDir.resolve("task.tson"),
                    pretty(withHistoryIds(skeleton, write.ids())));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        for (String id : write.stale()) {
            deleteSessionFileQuietly(historyFile(taskDir.resolve("history"), id));
        }
    }

    /** The ids and the leftovers of one history write. */
    private static final class HistoryWrite {
        private final List<String> ids;
        private final List<String> stale;

        HistoryWrite(List<String> ids, List<String> stale) {
            this.ids = ids;
            this.stale = stale;
        }

        List<String> ids() {
            return ids;
        }

        List<String> stale() {
            return stale;
        }
    }

    /**
     * The file name for an id.
     *
     * <p>Fixed width, so that a directory listing sorts into conversation order. A variable
     * width would sort "10" before "2" and quietly reorder a conversation for anyone
     * reading it by hand.
     */
    private static String idOf(long id) {
        return String.format("%016d", id);
    }

    private static NPath historyFile(NPath historyDir, String id) {
        return historyDir.resolve(id + ".tson");
    }

    private static Map<String, Deque<String>> indexExisting(NPath historyDir) {
        Map<String, Deque<String>> out = new LinkedHashMap<>();
        for (NPath f : sortedHistoryFiles(historyDir)) {
            try {
                String hash = NaruContentAddressedStore.hashOf(read(f));
                out.computeIfAbsent(hash, k -> new ArrayDeque<>()).add(f.name().substring(0, f.name().length() - 5));
            } catch (Exception ignored) {
                // an unreadable file simply is not a reuse candidate
            }
        }
        return out;
    }

    private static long nextId(NPath historyDir) {
        NPath f = historyDir.resolve("next-id");
        if (NaruFileIo.isFile(f)) {
            try {
                return Long.parseLong(NaruFileIo.readString(f).trim());
            } catch (Exception ignored) {
                // fall through: an unreadable counter must not reuse ids, so start high
                // enough that it cannot collide with what is already on disk
                return Long.MAX_VALUE / 2;
            }
        }
        long max = 0;
        for (NPath file : sortedHistoryFiles(historyDir)) {
            try {
                max = Math.max(max, Long.parseLong(file.name().substring(0, file.name().length() - 5)));
            } catch (NumberFormatException ignored) {
                // not a message file
            }
        }
        return max + 1;
    }

    @Override
    public NaruHistorySave saveHistory(String uuid, NaruSessionScope scope, long taskId,
                                        List<NaruMessage> messages) {
        recoverJournal(rootOf(scope).resolve(uuid));
        NPath dir = taskDir(rootOf(scope).resolve(uuid), taskId);
        NaruFileIo.mkdirs(dir);
        Set<String> before = referencedHistoryIds(dir);
        // the skeleton is left holding no history of its own when a caller saves history
        // directly: this method is told the messages, and the rest of the task is not this
        // method's business to invent
        NElement skeleton = taskSkeleton(dir);
        HistoryWrite write = writeHistory(dir, messages);
        recordCreatedMeta(dir, before, write.ids());
        pruneRemovedMeta(dir, before, write.ids());
        checkpointPoint("save:before-skeleton");
        commitHistory(dir, skeleton, write);
        int created = 0;
        for (String id : write.ids()) {
            if (!before.contains(id)) {
                created++;
            }
        }
        int deleted = 0;
        for (String id : write.stale()) {
            if (before.contains(id)) {
                deleted++;
            }
        }
        return new NaruHistorySave(taskId, created, Math.max(0, messages.size() - created), deleted,
                write.ids());
    }

    @Override
    public List<NaruMessage> loadHistory(String uuid, NaruSessionScope scope, long taskId) {
        recoverJournal(rootOf(scope).resolve(uuid));
        NPath dir = taskDir(rootOf(scope).resolve(uuid), taskId);
        NPath meta = dir.resolve("task.tson");
        if (!NaruFileIo.isFile(meta)) {
            return new ArrayList<>();
        }
        NElement element = NaruContentAddressedStore.parse(readText(meta));
        return readHistory(dir, element.asObject().get());
    }

    /**
     * A task's skeleton with its history list emptied.
     *
     * <p>Read from disk rather than invented, so saving history for a task that already
     * exists does not quietly drop the rest of it.
     */
    private NElement taskSkeleton(NPath taskDir) {
        NPath meta = taskDir.resolve("task.tson");
        if (!NaruFileIo.isFile(meta)) {
            return NObjectElementBuilder.of().build();
        }
        NObjectElementBuilder b = NObjectElementBuilder.of();
        for (NElement child : NaruContentAddressedStore.parse(readText(meta))
                .asObject().get().children()) {
            if (child.isNamedPair() && !"history".equals(child.asPair().get().key().asStringValue().orNull())) {
                b.add(child.asPair().get());
            }
        }
        return b.build();
    }

    // ---------------------------------------------------------------- routines

    @Override
    public List<String> routineNames(String uuid, NaruSessionScope scope) {
        recoverJournal(rootOf(scope).resolve(uuid));
        List<String> names = new ArrayList<>();
        for (NPath f : NaruFileIo.children(rootOf(scope).resolve(uuid).resolve("routines"))) {
            if (NaruFileIo.isFile(f) && f.name().endsWith(".tson")) {
                names.add(f.name().substring(0, f.name().length() - 5));
            }
        }
        names.sort(Comparator.naturalOrder());
        return names;
    }

    @Override
    public NOptional<NElement> loadRoutine(String uuid, NaruSessionScope scope, String name) {
        recoverJournal(rootOf(scope).resolve(uuid));
        NPath f = rootOf(scope).resolve(uuid).resolve("routines").resolve(name + ".tson");
        return NaruFileIo.isFile(f) ? NOptional.of(read(f)) : NOptional.ofEmpty();
    }

    @Override
    public void saveRoutine(String uuid, NaruSessionScope scope, String name, NElement element) {
        NPath dir = rootOf(scope).resolve(uuid).resolve("routines");
        NaruFileIo.mkdirs(dir);
        try {
            writeSessionFile(dir.resolve(name + ".tson"), pretty(element));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void deleteRoutine(String uuid, NaruSessionScope scope, String name) {
        try {
            deleteSessionFile(rootOf(scope).resolve(uuid).resolve("routines").resolve(name + ".tson"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ---------------------------------------------------------------- extensions

    @Override
    public NOptional<NElement> loadExtensionState(String uuid, NaruSessionScope scope, String extension) {
        recoverJournal(rootOf(scope).resolve(uuid));
        NPath f = rootOf(scope).resolve(uuid).resolve("ext").resolve(extension + ".tson");
        return NaruFileIo.isFile(f) ? NOptional.of(read(f)) : NOptional.ofEmpty();
    }

    @Override
    public void saveExtensionState(String uuid, NaruSessionScope scope, String extension, NElement element) {
        NPath dir = rootOf(scope).resolve(uuid).resolve("ext");
        NaruFileIo.mkdirs(dir);
        try {
            writeSessionFile(dir.resolve(extension + ".tson"), pretty(element));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void deleteExtensionState(String uuid, NaruSessionScope scope, String extension) {
        try {
            deleteSessionFile(rootOf(scope).resolve(uuid).resolve("ext").resolve(extension + ".tson"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    public void move(String uuid, NaruSessionScope from, NaruSessionScope to) {
        NPath src = rootOf(from).resolve(uuid);
        NPath dst = rootOf(to).resolve(uuid);
        try {
            forgetJournal(src);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (!NaruFileIo.isDirectory(src)) {
            throw new IllegalArgumentException("no session " + uuid + " in scope " + from);
        }
        if (NaruFileIo.exists(dst)) {
            // refuse rather than merge: two sessions with one uuid cannot both be right,
            // and silently overwriting loses whichever was there
            throw new IllegalStateException("session " + uuid + " already exists in scope " + to);
        }
        try {
            // A false return means the move went across filesystems and was staged as a
            // copy: the destination is complete, but arrived by copy rather than by a
            // single rename. Nothing is half-written and nothing is left behind, so this
            // is a completed move.
            NaruFileIo.moveTree(src, dst);
        } catch (IOException e) {
            // moveTree deletes the source only after the destination rename has succeeded,
            // so any failure here leaves the session exactly where it was
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public boolean delete(String uuid, NaruSessionScope scope) {
        NPath dir = rootOf(scope).resolve(uuid);
        if (!NaruFileIo.isDirectory(dir)) {
            return false;
        }
        try {
            forgetJournal(dir);
            NaruFileIo.deleteTreeIfExists(dir);
            return true;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public int purge(NaruSessionScope scope) {
        int n = 0;
        for (NPath dir : NaruFileIo.children(rootOf(scope))) {
            if (describe(dir, scope) != null) {
                try {
                    forgetJournal(dir);
                    NaruFileIo.deleteTreeIfExists(dir);
                    n++;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }
        return n;
    }

    // ---------------------------------------------------------------- history of state

    @Override
    public NaruSessionVersionStore versions(String uuid, NaruSessionScope scope) {
        return new NaruFileSessionVersionStore(sessionDirFor(uuid, scope), this);
    }

    @Override
    public NaruAuditStore audit(String uuid, NaruSessionScope scope) {
        return new NaruFileAuditStore(sessionDirFor(uuid, scope));
    }

    /**
     * The session directory, in whichever scope actually holds it.
     *
     * <p>Versions and audit are reachable from the session, so they are found by the
     * session rather than by a scope the caller may have guessed. Guessing wrong and
     * silently creating a second, empty version store next to the real one is the kind of
     * bug that only shows up as "my commits disappeared".
     */
    private NPath sessionDirFor(String uuid, NaruSessionScope scope) {
        NPath exact = rootOf(scope).resolve(uuid);
        if (NaruFileIo.isDirectory(exact)) {
            return exact;
        }
        NPath actual = sessionDir(uuid);
        if (actual == null) {
            throw new IllegalArgumentException("no session " + uuid);
        }
        return actual;
    }

    // ---------------------------------------------------------------- accessors for migration

    /** The private root, for migration code that has to recognise the old layout. */
    public NPath privateRoot() {
        return privateRoot;
    }

    public NPath publicRoot() {
        return publicRoot;
    }

    /** Where versions lived before they lived under the session: {@code .naru/local/snapshot/<uuid>}. */
    public NPath legacyRoot() {
        return legacyRoot;
    }

    @Override
    public void close() {
        // what is still unsynced is made durable before the store goes away
        for (Map.Entry<java.nio.file.Path, NaruFileJournal> e : journals.entrySet()) {
            if (sessionFolderOf(e.getKey().resolve(NaruFileJournal.FILE_NAME)) == null) {
                continue;
            }
            NaruFileJournal journal = e.getValue();
            try {
                journal.sync();
            } catch (IOException ignored) {
                // closing must not fail on one session; its log replays on the next open
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    /**
     * Serializes an element the way a human would want to read it.
     *
     * <p>Each thread formats with a pretty formatter of its own. The shared one
     * ({@code NElementFormatterStyle.PRETTY}) is a single instance whose option cache fills
     * on first use with no lock, so two sessions saving at once could throw
     * {@code ConcurrentModificationException} from inside it. This used to be a global lock
     * instead, and with hundreds of sessions that lock was the store's worst contention
     * point. {@code NaruFilePrettyConcurrencyTest} formats from many fresh threads at once.
     */
    static String pretty(NElement element) {
        return net.thevpc.nuts.elem.NElementWriter.ofTson().ntf(false)
                .formatter(PRETTY.get())
                .formatPlain(element);
    }

    private static final ThreadLocal<net.thevpc.nuts.elem.NElementFormatter> PRETTY = ThreadLocal.withInitial(
            () -> net.thevpc.nuts.elem.NElementFormatter.ofPretty().builder().build());

    /**
     * Reads a file, turning an I/O failure into an unchecked one.
     *
     * <p>The store's own methods do not declare {@link IOException}, because every caller
     * of them is code that has no useful way to recover and would only forward the same
     * exception one layer up.
     */
    private static String readText(NPath file) {
        try {
            return NaruFileIo.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static NElement read(NPath file) {
        try {
            return NaruContentAddressedStore.parse(NaruFileIo.readString(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
