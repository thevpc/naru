package net.thevpc.naru.api.store;

import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.util.NIllegalArgumentException;
import net.thevpc.nuts.util.NOptional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The durable state of NARU sessions, as logical records.
 *
 * <p>Every method takes and returns values. There is no path in this interface, no file
 * name, no "write {@code session.tson}" -- which is the whole point. A caller that knows
 * how a message is laid out on disk has already lost the ability to swap the layout out,
 * and every other backend would have to be reverse-engineered back out of the engine.
 *
 * <h2>What a store must guarantee</h2>
 * <ul>
 *   <li><b>Atomicity per record.</b> A record is either wholly there or not there. A
 *       process killed mid-write must never leave a half-written task behind, because the
 *       session is expected to survive that.</li>
 *   <li><b>Durability on return.</b> When a write returns, it is readable. Nothing is left
 *       in a buffer "to be flushed later" across a call the caller believes finished.</li>
 *   <li><b>One writer.</b> A session is written through a single writer -- the agent's
 *       mailbox -- so a store may assume its own operations on one session do not overlap.
 *       It must still be safe against a second process, because a user can absolutely run
 *       two.</li>
 *   <li><b>Never lose an id.</b> Ids handed out for history items are never reused for
 *       different content, so a stale reference cannot resolve to the wrong message.</li>
 * </ul>
 *
 * <h2>What a store need not guarantee</h2>
 * <ul>
 *   <li>Ordering of the catalog. {@link #list} is sorted by modification time, newest
 *       first, by this interface's contract, so callers need not sort.</li>
 *   <li>Cheap {@link #find}. It may scan.</li>
 * </ul>
 */
public interface NaruSessionStore extends AutoCloseable {

    /**
     * Query one task's durable message records in history-position order. Stores with separate
     * message records should override this method to read only the requested page; the fallback
     * keeps older store implementations source compatible.
     */
    default NaruMessagePage queryMessages(String uuid, NaruSessionScope scope, long taskId,
                                           NaruMessageQuery query) {
        NaruTaskState state = loadTask(uuid, scope, taskId).orNull();
        if (state == null) return new NaruMessagePage(List.of(), null, null, false);
        NaruMessageStoreState meta = NaruMessageStoreState.of(loadMessageStoreState(uuid, scope, taskId));
        List<String> ids = state.historyIds();
        List<NaruMessage> history = state.history();
        List<NaruStoredMessage> ordered = new ArrayList<>();
        if (!ids.isEmpty() && ids.size() == history.size()) {
            for (int i = 0; i < ids.size(); i++) {
                ordered.add(stored(ids.get(i), history.get(i), meta));
            }
        } else if (ids.isEmpty()) {
            // legacy inline history has no ids yet: stable synthetic positions let paging work
            for (int i = 0; i < history.size(); i++) {
                String id = "legacy-" + (i + 1);
                ordered.add(new NaruStoredMessage(id, i + 1L, history.get(i), meta.createdAt(id)));
            }
        } else {
            for (int i = 0; i < ids.size() && i < history.size(); i++) {
                ordered.add(stored(ids.get(i), history.get(i), meta));
            }
        }
        return page(ordered, query, meta);
    }

    private static NaruStoredMessage stored(String id, NaruMessage message, NaruMessageStoreState meta) {
        return new NaruStoredMessage(id, meta.sequenceFor(id), message, meta.createdAt(id));
    }

    private static NaruMessagePage page(List<NaruStoredMessage> ordered, NaruMessageQuery query,
                                        NaruMessageStoreState meta) {
        boolean backward = query.direction() == NaruMessageQueryDirection.BACKWARD;
        int start = backward ? ordered.size() - 1 : 0;
        int step = backward ? -1 : 1;
        int cursorIndex = -1;
        if (query.cursor() != null) {
            for (int i = 0; i < ordered.size(); i++) {
                if (ordered.get(i).id().equals(query.cursor())) {
                    cursorIndex = i;
                    break;
                }
            }
        }
        long fallbackCursorSeq = query.cursor() == null ? Long.MIN_VALUE : meta.sequenceFor(query.cursor());
        if (query.cursor() != null && cursorIndex >= 0) {
            start = cursorIndex + step;
        }
        List<NaruStoredMessage> selected = new ArrayList<>();
        boolean more = false;
        for (int i = start; i >= 0 && i < ordered.size(); i += step) {
            NaruStoredMessage item = ordered.get(i);
            if (query.cursor() != null && cursorIndex < 0) {
                // cursor message was removed: resume by immutable creation sequence
                long seq = item.creationSequence();
                if (!backward ? seq <= fallbackCursorSeq : seq >= fallbackCursorSeq) continue;
            }
            NaruMessage message = item.message();
            if (message == null) continue;
            if (!query.roles().isEmpty() && !query.roles().contains(message.getRole())) continue;
            if (!query.acceptsInstant(item.createdAt())) continue;
            if (selected.size() == query.limit()) {
                more = true;
                break;
            }
            selected.add(item);
        }
        String next = more && !selected.isEmpty() ? selected.get(selected.size() - 1).id() : null;
        String previous = selected.isEmpty() ? null : selected.get(0).id();
        return new NaruMessagePage(selected, next, previous, more);
    }

    /**
     * Optional durable sidecar state for a task's message store (creation timestamps, immutable
     * creation sequences and idempotency-key bindings). Backends normally override these two
     * methods with a real sidecar record; the default keeps the state in the task skeleton so an
     * older store still gets functional behavior without a schema change.
     */
    default NElement loadMessageStoreState(String uuid, NaruSessionScope scope, long taskId) {
        NaruTaskState state = loadTaskSkeleton(uuid, scope, taskId).orNull();
        if (state == null || state.skeleton() == null || !state.skeleton().isAnyObject()) {
            return null;
        }
        return state.skeleton().asObject().get().get("messageStoreState").orNull();
    }

    default void saveMessageStoreState(String uuid, NaruSessionScope scope, long taskId, NElement state) {
        NaruTaskState stored = loadTask(uuid, scope, taskId).orNull();
        if (stored == null) {
            return;
        }
        net.thevpc.nuts.elem.NObjectElementBuilder b = net.thevpc.nuts.elem.NObjectElementBuilder.of();
        for (NElement child : stored.skeleton().asObject().get().children()) {
            if (child.isNamedPair()) {
                String key = child.asPair().get().key().asStringValue().orNull();
                if (!"messageStoreState".equals(key)) {
                    b.add(child.asPair().get());
                }
            }
        }
        if (state != null) {
            b.set("messageStoreState", state);
        }
        saveTask(uuid, scope, NaruTaskState.of(taskId, b.build(), stored.historyIds(), stored.history()));
    }

    /** Hierarchical view of this session's task records. Existing flat APIs remain supported. */
    default NaruTaskStore tasks(String uuid, NaruSessionScope scope) {
        NaruSessionStore owner = this;
        return new NaruTaskStore() {
            private final Map<Long, NaruMessageStore> messageStores = new java.util.HashMap<>();
            public List<Long> list() { return owner.taskIds(uuid, scope); }
            public NOptional<NaruTaskState> load(long id) { return owner.loadTask(uuid, scope, id); }
            public NOptional<NaruTaskState> loadSkeleton(long id) { return owner.loadTaskSkeleton(uuid, scope, id); }
            public void save(NaruTaskState task) { owner.saveTask(uuid, scope, task); }
            public void delete(long id) { owner.deleteTask(uuid, scope, id); }
            public synchronized NaruMessageStore messages(long taskId) {
                return messageStores.computeIfAbsent(taskId, id -> new NaruMessageStore() {
                    private NaruTaskState state() {
                        return owner.loadTask(uuid, scope, id).orNull();
                    }
                    private NaruMessageStoreState meta() {
                        return NaruMessageStoreState.of(owner.loadMessageStoreState(uuid, scope, id));
                    }
                    private NaruStoredMessage existingForKey(NaruMessageStoreState meta, String key) {
                        if (key == null) return null;
                        String existingId = meta.idForKey(key);
                        if (existingId == null) return null;
                        NaruTaskState s = state();
                        if (s != null) {
                            int index = s.historyIds().indexOf(existingId);
                            if (index >= 0 && index < s.history().size()) {
                                return new NaruStoredMessage(existingId, meta.sequenceFor(existingId),
                                        s.history().get(index), meta.createdAt(existingId));
                            }
                        }
                        meta.remove(existingId);
                        owner.saveMessageStoreState(uuid, scope, id, meta.toElement());
                        return null;
                    }
                    private NElement skeletonOf(NaruTaskState s) {
                        if (s != null && s.skeleton() != null) {
                            return NaruTaskState.withoutHistory(s.skeleton());
                        }
                        return net.thevpc.nuts.elem.NObjectElementBuilder.of()
                                .set("id", id)
                                .set("name", "task-" + id)
                                .build();
                    }
                    public synchronized NaruStoredMessage append(NaruMessage message, String key) {
                        NaruMessageStoreState meta = meta();
                        NaruStoredMessage same = existingForKey(meta, key);
                        if (same != null) return same;
                        NaruTaskState s = state();
                        List<String> oldIds = s == null ? List.of() : List.copyOf(s.historyIds());
                        List<String> ids = owner.appendHistory(uuid, scope, id, skeletonOf(s), oldIds, List.of(message));
                        String newId = ids.get(ids.size() - 1);
                        NaruMessageStoreState latest = meta();
                        long seq = latest.storedSequence(newId) != null
                                ? latest.sequenceFor(newId) : latest.nextSequence(ids);
                        Instant now = latest.createdAt(newId) == null ? Instant.now() : latest.createdAt(newId);
                        latest.recordCreated(newId, now, seq);
                        latest.bindKey(key, newId);
                        owner.saveMessageStoreState(uuid, scope, id, latest.toElement());
                        return new NaruStoredMessage(newId, seq, message, now);
                    }
                    public synchronized NaruStoredMessage insertAfter(String afterId,
                            NaruMessage message, String key) {
                        NaruMessageStoreState meta = meta();
                        NaruStoredMessage same = existingForKey(meta, key);
                        if (same != null) return same;
                        NaruTaskState s = state();
                        if (s == null) throw new IllegalArgumentException("unknown task " + id);
                        int index = s.historyIds().indexOf(afterId);
                        if (index < 0) throw new IllegalArgumentException("unknown message " + afterId);
                        List<String> oldIds = List.copyOf(s.historyIds());
                        NElement skeleton = skeletonOf(s);
                        List<String> appendedIds = owner.appendHistory(uuid, scope, id, skeleton,
                                oldIds, List.of(message));
                        String newId = appendedIds.get(appendedIds.size() - 1);
                        List<String> reordered = new ArrayList<>(oldIds);
                        reordered.add(index + 1, newId);
                        owner.saveTaskSkeleton(uuid, scope, NaruTaskState.of(id, skeleton, reordered, List.of()));
                        NaruMessageStoreState latest = meta();
                        long seq = latest.storedSequence(newId) != null
                                ? latest.sequenceFor(newId) : latest.nextSequence(reordered);
                        Instant now = latest.createdAt(newId) == null ? Instant.now() : latest.createdAt(newId);
                        latest.recordCreated(newId, now, seq);
                        latest.bindKey(key, newId);
                        owner.saveMessageStoreState(uuid, scope, id, latest.toElement());
                        return new NaruStoredMessage(newId, seq, message, now);
                    }
                    public synchronized void delete(List<String> ids) {
                        NaruTaskState s = state();
                        if (s == null) return;
                        List<NaruMessage> history = new ArrayList<>();
                        for (int i = 0; i < s.historyIds().size() && i < s.history().size(); i++) {
                            if (!ids.contains(s.historyIds().get(i))) history.add(s.history().get(i));
                        }
                        owner.saveHistory(uuid, scope, id, history);
                        NaruMessageStoreState meta = meta();
                        for (String removed : ids) meta.remove(removed);
                        owner.saveMessageStoreState(uuid, scope, id, meta.toElement());
                    }
                    public synchronized List<NaruStoredMessage> get(List<String> ids) {
                        NaruTaskState s = state();
                        List<NaruStoredMessage> out = new ArrayList<>();
                        if (s == null) return out;
                        NaruMessageStoreState meta = meta();
                        for (int i = 0; i < s.historyIds().size() && i < s.history().size(); i++) {
                            String mid = s.historyIds().get(i);
                            if (ids.contains(mid)) out.add(stored(mid, s.history().get(i), meta));
                        }
                        return out;
                    }
                    public synchronized NaruMessagePage query(NaruMessageQuery query) {
                        return owner.queryMessages(uuid, scope, id, query);
                    }
                });
            }
        };
    }

    /** Loads only the task skeleton when supported. */
    default NOptional<NaruTaskState> loadTaskSkeleton(String uuid, NaruSessionScope scope, long taskId) {
        return loadTask(uuid, scope, taskId);
    }

    private static long sequence(String id) {
        return NaruMessageStoreState.defaultSequence(id);
    }

    private static long parseCursor(String cursor) {
        if (cursor == null) return -1;
        return sequence(cursor);
    }

    // ---------------------------------------------------------------- catalog

    /** Sessions in one scope, newest modification first. */
    List<NaruSessionRef> list(NaruSessionScope scope);

    /** Both scopes, newest first. */
    List<NaruSessionRef> list();

    /**
     * Resolves a uuid, a name, or a 1-based index into the listing, to a uuid. Empty when
     * nothing matches. Indexes are into {@link #list()} so that what a user counted in
     * {@code /session list} is what they get back.
     */
    NOptional<String> findUuid(String uuidOrNameOrIndex);

    /** Where a session's state is, read off the location rather than remembered. */
    NOptional<NaruSessionScope> scopeOf(String uuid);

    boolean exists(String uuid, NaruSessionScope scope);

    // ---------------------------------------------------------------- metadata

    void create(NaruSessionData data, NaruSessionScope scope);

    /**
     * The number for the next placeholder name ({@code Session N}), allocated once and never
     * handed out again.
     *
     * <p>Global to the store rather than per project or per scope, because a session moves
     * between projects and a per-project counter would put two sessions in one listing under
     * the same label. It is also never reused after a deletion: a placeholder is the name a
     * user sees before they have a better one, and a {@code Session 7} that turns out to be
     * a different conversation than the {@code Session 7} they remembered is worse than a
     * gap in the numbering.
     *
     * <h2>What an implementation owes this</h2>
     * A single atomic increment. Two callers asking at once -- two sessions created in one
     * process, or two processes over one shared directory -- must never receive the same
     * number, and a number must never come back after the process that took it died before
     * writing it down. A file store does it under its own metadata lock; a database should
     * do it with {@code INSERT ... RETURNING}, a sequence, or an
     * {@code UPDATE ... SET n = n + 1} in a single statement, and the contract asks for
     * nothing more than that. It is a method rather than a field on a session so that a
     * backend can keep the counter wherever it belongs to it.
     *
     * <p>Seeding is part of the guarantee: when the counter does not exist yet, the first
     * number must be above every {@code Session N} already in the store, so an installation
     * that has sessions but no counter does not immediately collide with them.
     */
    long nextSessionNumber();

    /** Atomically creates a session only when no record with this id exists. */
    default boolean createIfAbsent(NaruSessionData data, NaruSessionScope scope) {
        if (exists(data.uuid(), scope)) return false;
        create(data, scope);
        return true;
    }

    NOptional<NaruSessionData> loadData(String uuid, NaruSessionScope scope);

    void saveData(NaruSessionData data, NaruSessionScope scope);

    /** CAS metadata checkpoint. A successful call increments and returns the version. */
    default long compareAndSetData(NaruSessionData data, NaruSessionScope scope, long expectedVersion) {
        NaruSessionData current = loadData(data.uuid(), scope).orNull();
        long actual = current == null ? -1 : current.version();
        if (actual != expectedVersion) throw new NaruSessionConflictException(data.uuid(), expectedVersion, actual);
        data.version(expectedVersion + 1);
        saveData(data, scope);
        return data.version();
    }

    // ---------------------------------------------------------------- project-aware queries

    /**
     * One keyset page of session headers. The default implementation scans the catalog and
     * loads headers row by row — correct on every backend, lazy on none; file stores
     * should override with a single header pass.
     *
     * <p>Pagination is keyset over {@code (modificationInstant, uuid)}, stable under
     * concurrent inserts: no duplicates, and no row that existed for the whole traversal
     * is skipped. The cursor belongs to the sort that minted it.
     */
    default NaruPage<NaruSessionSummary> findByQuery(NaruSessionQuery query) {
        final NaruSessionQuery q = query == null ? NaruSessionQuery.first() : query;
        if (q.sort() != NaruSessionSort.UPDATED_DESC) {
            throw new NIllegalArgumentException(NMsg.ofC("unsupported session sort: %s", q.sort()));
        }
        List<NaruSessionSummary> rows = new ArrayList<>();
        for (NaruSessionRef ref : list()) {
            NaruSessionData data = loadData(ref.uuid(), ref.scope()).orNull();
            if (data == null) continue;
            NaruSessionSummary s = NaruSessionSummary.of(data, ref.scope());
            if (!q.projectFilter().matches(s.projectId())) continue;
            if (!q.user().matches(s.user())) continue;
            rows.add(s);
        }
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

    /**
     * How many sessions name each project, plus the standalone count. The default pages
     * through {@link #findByQuery}; stores are expected to answer this with one pass over
     * their session headers, because the tree calls it for every listing.
     */
    default NaruProjectSessionCounts countByProject() {
        java.util.Map<String, Long> counts = new java.util.HashMap<>();
        long none = 0;
        String cursor = null;
        while (true) {
            NaruPage<NaruSessionSummary> page = findByQuery(
                    new NaruSessionQuery(cursor, NaruSessionSort.UPDATED_DESC,
                            NaruProjectFilter.any(), NaruUserFilter.any(), NaruSessionQuery.MAX_LIMIT));
            for (NaruSessionSummary s : page.items()) {
                if (s.projectId() == null) none++;
                else counts.merge(s.projectId(), 1L, Long::sum);
            }
            if (page.nextCursor() == null) break;
            cursor = page.nextCursor();
        }
        return new NaruProjectSessionCounts(counts, none);
    }

    /**
     * Re-points one session at a project — a metadata change only: never the directory,
     * never the location, never any task, message, or environment content. The header is
     * rewritten under the store's own version check and the version token is bumped.
     *
     * @return the stored row after the move
     */
    default NaruSessionData reassignProject(String uuid, NaruSessionScope scope,
                                            long expectedVersion, String projectIdOrNull) {
        NaruSessionData current = loadData(uuid, scope).orElseThrow(
                () -> new NIllegalArgumentException(NMsg.ofC("no session %s in scope %s", uuid, scope)));
        current.projectId(projectIdOrNull);
        compareAndSetData(current, scope, expectedVersion);
        return current;
    }

    /** Same, resolving the scope from the location. */
    default NaruSessionData reassignProject(String uuid, long expectedVersion, String projectIdOrNull) {
        NaruSessionScope scope = scopeOf(uuid).orNull();
        if (scope == null) {
            throw new NIllegalArgumentException(NMsg.ofC("no session %s", uuid));
        }
        return reassignProject(uuid, scope, expectedVersion, projectIdOrNull);
    }

    /** The ids of the sessions of one project (null for the standalone ones). */
    default List<String> findSessionIdsByProject(String projectIdOrNull) {
        List<String> out = new ArrayList<>();
        String cursor = null;
        while (true) {
            NaruPage<NaruSessionSummary> page = findByQuery(
                    new NaruSessionQuery(cursor, NaruSessionSort.UPDATED_DESC,
                            projectIdOrNull == null ? NaruProjectFilter.none() : NaruProjectFilter.ofId(projectIdOrNull),
                            NaruUserFilter.any(), NaruSessionQuery.MAX_LIMIT));
            for (NaruSessionSummary s : page.items()) out.add(s.uuid());
            if (page.nextCursor() == null) break;
            cursor = page.nextCursor();
        }
        return out;
    }

    // ---------------------------------------------------------------- tasks

    /**
     * Writes a task's skeleton and its history together.
     *
     * <p>Atomic with respect to {@link #loadTask}: a caller either sees the old task or
     * the new one, never a skeleton whose history ids point at messages that were not
     * written yet.
     */
    void saveTask(String uuid, NaruSessionScope scope, NaruTaskState task);

    /** Updates task metadata while preserving the already committed history bodies. */
    default void saveTaskSkeleton(String uuid, NaruSessionScope scope, NaruTaskState task) {
        saveTask(uuid, scope, task);
    }

    /** Saves a task and returns its committed position-ordered message ids. */
    default List<String> saveTaskAndGetHistoryIds(String uuid, NaruSessionScope scope, NaruTaskState task) {
        saveTask(uuid, scope, task);
        NaruTaskState saved = loadTask(uuid, scope, task.id()).orNull();
        return saved == null ? List.of() : saved.historyIds();
    }

    NOptional<NaruTaskState> loadTask(String uuid, NaruSessionScope scope, long taskId);

    List<Long> taskIds(String uuid, NaruSessionScope scope);

    /** Task ids whose persisted skeleton marks them as conversations, including terminal tasks. */
    default List<Long> conversationTaskIds(String uuid, NaruSessionScope scope) {
        List<Long> out = new java.util.ArrayList<>();
        for (long id : taskIds(uuid, scope)) {
            NaruTaskState state = loadTaskSkeleton(uuid, scope, id).orNull();
            if (state != null && state.skeleton().asObject().get()
                    .getBooleanValue("conversation").orElse(false)) out.add(id);
        }
        return java.util.Collections.unmodifiableList(out);
    }

    void deleteTask(String uuid, NaruSessionScope scope, long taskId);

    // ---------------------------------------------------------------- history

    /**
     * Replaces a task's history with the given messages.
     *
     * <p>Reconciles against what is already stored, by content: messages that are already
     * there keep their file, so the common case -- appending one message to a long
     * conversation -- writes one file and rewrites the skeleton, not the conversation.
     *
     * <p>Duplicates are kept as duplicates. Two identical messages in a row are two
     * messages; deduplicating them would silently change what the model sees on the next
     * turn. Where two identical messages land side by side, each gets its own id.
     *
     * <p>An id is never reused for different content. Files the new list does not refer to
     * are deleted <em>after</em> the skeleton that stopped referring to them is committed,
     * so a crash in between leaves an unreferenced file rather than a dangling reference.
     */
    NaruHistorySave saveHistory(String uuid, NaruSessionScope scope, long taskId, List<NaruMessage> messages);

    List<NaruMessage> loadHistory(String uuid, NaruSessionScope scope, long taskId);

    /**
     * Adds {@code appended} after a task's stored history and stores {@code skeleton} with it.
     * <p>
     * The engine calls this when the messages already stored, {@code storedIds} in order, are
     * unchanged and only new ones follow: the common case of every turn. A store that can add
     * a message without touching the others should, so a checkpoint costs the new messages
     * rather than the conversation. This default rewrites the task, which is correct for any
     * store.
     *
     * @param skeleton the task without its history, as {@link NaruTaskState#withoutHistory}
     * @return the ids of the whole history, {@code storedIds} first
     */
    default List<String> appendHistory(String uuid, NaruSessionScope scope, long taskId, NElement skeleton,
                                       List<String> storedIds, List<NaruMessage> appended) {
        List<NaruMessage> all = new ArrayList<>(loadHistory(uuid, scope, taskId));
        all.addAll(appended);
        List<String> before = loadTask(uuid, scope, taskId).map(NaruTaskState::historyIds).orElse(List.of());
        List<String> ids = saveTaskAndGetHistoryIds(uuid, scope, NaruTaskState.of(taskId, skeleton, List.of(), all));
        NaruMessageStoreState meta = NaruMessageStoreState.of(loadMessageStoreState(uuid, scope, taskId));
        Instant now = Instant.now();
        long nextSeq = meta.nextSequence(ids);
        boolean changed = false;
        for (String id : ids) {
            if (!before.contains(id) && meta.storedSequence(id) == null) {
                meta.recordCreated(id, now, nextSeq++);
                changed = true;
            }
        }
        if (changed) saveMessageStoreState(uuid, scope, taskId, meta.toElement());
        return ids;
    }

    /**
     * Makes everything written for a session so far survive a power loss.
     * <p>
     * The engine calls it where losing work would be visible: when a turn ends (the task
     * waits for input, the session is saved or hibernates). A store that defers its disk
     * syncs between those points, as the file store does, must have made them by the time
     * this returns. A store whose every write is already durable has nothing to do.
     */
    default void sync(String uuid, NaruSessionScope scope) {
    }

    // ---------------------------------------------------------------- routines

    List<String> routineNames(String uuid, NaruSessionScope scope);

    NOptional<NElement> loadRoutine(String uuid, NaruSessionScope scope, String name);

    void saveRoutine(String uuid, NaruSessionScope scope, String name, NElement element);

    void deleteRoutine(String uuid, NaruSessionScope scope, String name);

    // ---------------------------------------------------------------- extensions

    /**
     * Extension-owned state. Opaque to the core, which is what lets an extension persist
     * whatever shape it likes without a store change.
     */
    NOptional<NElement> loadExtensionState(String uuid, NaruSessionScope scope, String extension);

    void saveExtensionState(String uuid, NaruSessionScope scope, String extension, NElement element);

    void deleteExtensionState(String uuid, NaruSessionScope scope, String extension);

    // ---------------------------------------------------------------- lifecycle

    /**
     * Moves a session from one scope to the other, carrying everything under the session --
     * tasks, history, routines, extension state, versions and audit -- to the new location.
     *
     * <p>Atomic where the platform allows it. Must fail, and change nothing, if a session
     * already exists at the destination.
     */
    void move(String uuid, NaruSessionScope from, NaruSessionScope to);

    boolean delete(String uuid, NaruSessionScope scope);

    /** Removes every session in one scope. Returns how many. */
    int purge(NaruSessionScope scope);

    // ---------------------------------------------------------------- history of state

    /**
     * Versioned state for this session, in this scope.
     *
     * <p>Distinct from {@link #list} on purpose: what is on disk right now is not a version
     * until it has been committed, and a restore that quietly wrote into the live store
     * would make the two indistinguishable.
     */
    NaruSessionVersionStore versions(String uuid, NaruSessionScope scope);

    /** The audit log for this session. */
    NaruAuditStore audit(String uuid, NaruSessionScope scope);

    @Override
    void close();
}
