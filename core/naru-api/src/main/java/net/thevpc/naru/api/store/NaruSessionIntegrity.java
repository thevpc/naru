package net.thevpc.naru.api.store;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Read-only structural verification of a stored session, plus a conservative repair
 * that drops dangling history references without touching valid messages.
 */
public final class NaruSessionIntegrity {

    private NaruSessionIntegrity() {
    }

    public static NaruSessionIntegrityReport verify(NaruSessionStore store, String uuid, NaruSessionScope scope) {
        List<NaruSessionIntegrityReport.Issue> issues = new ArrayList<>();
        if (store == null) {
            issues.add(new NaruSessionIntegrityReport.Issue("no_store", 0, null, "no session store is available"));
            return new NaruSessionIntegrityReport(uuid, scope, 0, 0, issues);
        }
        try {
            if (store.loadData(uuid, scope) == null || !store.loadData(uuid, scope).isPresent()) {
                issues.add(new NaruSessionIntegrityReport.Issue("missing_metadata", 0, null,
                        "session metadata is missing in scope " + scope));
            }
        } catch (RuntimeException e) {
            issues.add(new NaruSessionIntegrityReport.Issue("unreadable_metadata", 0, null,
                    String.valueOf(e.getMessage())));
        }
        int checked = 0;
        List<Long> taskIds = List.of();
        try {
            taskIds = store.taskIds(uuid, scope);
        } catch (RuntimeException e) {
            issues.add(new NaruSessionIntegrityReport.Issue("unreadable_tasks", 0, null,
                    String.valueOf(e.getMessage())));
        }
        for (long taskId : taskIds) {
            checked++;
            NaruTaskState state;
            try {
                state = store.loadTask(uuid, scope, taskId).orNull();
            } catch (RuntimeException e) {
                issues.add(new NaruSessionIntegrityReport.Issue("unreadable_task", taskId, null,
                        String.valueOf(e.getMessage())));
                continue;
            }
            if (state == null) {
                issues.add(new NaruSessionIntegrityReport.Issue("missing_task", taskId, null,
                        "task skeleton is missing"));
                continue;
            }
            List<String> ids = state.historyIds();
            Set<String> seen = new HashSet<>();
            for (String id : ids) {
                if (id == null || id.isBlank()) {
                    issues.add(new NaruSessionIntegrityReport.Issue("blank_history_id", taskId, null,
                            "history id is blank"));
                } else if (!seen.add(id)) {
                    issues.add(new NaruSessionIntegrityReport.Issue("duplicate_history_id", taskId, id,
                            "history id is referenced more than once"));
                }
            }
            Set<String> present = new HashSet<>();
            String cursor = null;
            try {
                while (true) {
                    NaruMessagePage page = store.queryMessages(uuid, scope, taskId,
                            new NaruMessageQuery(cursor, NaruMessageQueryDirection.FORWARD,
                                    500, Set.of(), null, null));
                    for (NaruStoredMessage m : page.items()) present.add(m.id());
                    if (page.nextCursor() == null || !page.hasMore()) break;
                    cursor = page.nextCursor();
                }
            } catch (RuntimeException e) {
                issues.add(new NaruSessionIntegrityReport.Issue("unreadable_history", taskId, null,
                        String.valueOf(e.getMessage())));
                continue;
            }
            for (String id : seen) {
                if (!present.contains(id)) {
                    issues.add(new NaruSessionIntegrityReport.Issue("dangling_history_id", taskId, id,
                            "history id does not resolve to a stored message"));
                }
            }
            // Legacy inline histories have bodies in the skeleton and no ids yet; that is a
            // compatible old format, not a dangling reference. Repair migrates them on demand.
            if (!state.historyIds().isEmpty() && state.history().size() != state.historyIds().size()) {
                issues.add(new NaruSessionIntegrityReport.Issue("history_count_mismatch", taskId, null,
                        "skeleton lists " + state.historyIds().size()
                                + " ids but " + state.history().size() + " messages resolved"));
            }
        }
        return new NaruSessionIntegrityReport(uuid, scope, checked, 0, issues);
    }

    /**
     * Re-saves each task that has dangling or duplicate history references using its
     * currently resolvable messages, then verifies again. Valid messages keep their
     * content; orphaned references/files are dropped rather than guessed at.
     */
    public static NaruSessionIntegrityReport repair(NaruSessionStore store, String uuid, NaruSessionScope scope) {
        if (store == null) {
            return verify(null, uuid, scope);
        }
        int repaired = 0;
        for (long taskId : store.taskIds(uuid, scope)) {
            NaruTaskState state;
            try {
                state = store.loadTask(uuid, scope, taskId).orNull();
            } catch (RuntimeException e) {
                continue;
            }
            if (state == null) continue;
            Set<String> seen = new HashSet<>();
            boolean duplicate = false;
            for (String id : state.historyIds()) {
                if (!seen.add(id)) duplicate = true;
            }
            boolean dangling = state.historyIds().size() != state.history().size() || duplicate;
            if (!dangling) {
                // queryMessages catches ids that loadTask skipped because their files are gone
                Set<String> present = new HashSet<>();
                String cursor = null;
                while (true) {
                    NaruMessagePage page = store.queryMessages(uuid, scope, taskId,
                            new NaruMessageQuery(cursor, NaruMessageQueryDirection.FORWARD,
                                    500, Set.of(), null, null));
                    for (NaruStoredMessage m : page.items()) present.add(m.id());
                    if (page.nextCursor() == null || !page.hasMore()) break;
                    cursor = page.nextCursor();
                }
                for (String id : seen) {
                    if (id != null && !present.contains(id)) {
                        dangling = true;
                        break;
                    }
                }
            }
            if (dangling) {
                store.saveHistory(uuid, scope, taskId, state.history());
                repaired++;
            }
        }
        NaruSessionIntegrityReport after = verify(store, uuid, scope);
        return new NaruSessionIntegrityReport(uuid, scope, after.tasksChecked(), repaired, after.issues());
    }
}
