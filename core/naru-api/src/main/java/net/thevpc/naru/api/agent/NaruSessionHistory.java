package net.thevpc.naru.api.agent;

import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.store.NaruSessionScope;
import net.thevpc.naru.api.store.NaruSessionStore;
import net.thevpc.naru.api.store.NaruTaskState;
import net.thevpc.nuts.elem.NElement;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Reads a conversation's durable history without activating a live session. This is the
 * shared path used by HTTP history endpoints, reconnecting ACP clients and library hosts
 * that render saved transcripts.
 */
public final class NaruSessionHistory {

    /** Stored messages of one task, oldest first. */
    public record TaskMessages(long taskId, String taskName, List<NaruMessage> messages) {
        public TaskMessages {
            taskName = taskName == null ? "task-" + taskId : taskName;
            messages = messages == null ? List.of() : List.copyOf(messages);
        }
    }

    private NaruSessionHistory() {
    }

    /**
     * Reads the stored (or live, when still loaded) tasks and messages for a session.
     * Returns an empty list when the session is unknown or the workspace exposes no
     * readable session store.
     */
    public static List<TaskMessages> read(NaruWorkspace workspace, String sessionId) {
        if (workspace == null || sessionId == null || sessionId.isBlank()) return List.of();
        NaruSession live = null;
        try {
            live = workspace.session(sessionId).orNull();
        } catch (RuntimeException ignored) {
        }
        if (live != null && live.isRunning()) {
            try {
                return fromLive(live);
            } catch (RuntimeException ignored) {
                // fall through to the durable store
            }
        }
        try {
            NaruSessionStoreManager catalog = workspace.sessionCatalog();
            List<NaruResourceInfo> rows = catalog.list();
            NaruResourceInfo found = null;
            for (NaruResourceInfo info : rows) {
                if (info != null && sessionId.equals(info.getUuid())) {
                    found = info;
                    break;
                }
            }
            if (found == null) return List.of();
            NaruSessionStore store = catalog.sessionStore();
            NaruSessionScope scope = store.scopeOf(found.getUuid()).orNull();
            if (scope == null) {
                scope = found.getVisibility() == NaruVisibility.PUBLIC
                        ? NaruSessionScope.PUBLIC : NaruSessionScope.PRIVATE;
            }
            List<Long> ids = new ArrayList<>(store.taskIds(found.getUuid(), scope));
            ids.sort(Comparator.naturalOrder());
            List<TaskMessages> out = new ArrayList<>();
            for (long taskId : ids) {
                List<NaruMessage> history = store.loadHistory(found.getUuid(), scope, taskId);
                String taskName = null;
                try {
                    NaruTaskState skeleton = store.loadTaskSkeleton(found.getUuid(), scope, taskId).orNull();
                    if (skeleton != null && skeleton.skeleton() != null
                            && skeleton.skeleton().isAnyObject()) {
                        NElement name = skeleton.skeleton().asObject().get().get("name").orNull();
                        if (name != null) taskName = name.asStringValue().orNull();
                    }
                } catch (RuntimeException ignored) {
                }
                if (history != null && !history.isEmpty()) {
                    out.add(new TaskMessages(taskId, taskName, history));
                }
            }
            return out;
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private static List<TaskMessages> fromLive(NaruSession live) {
        List<TaskMessages> out = new ArrayList<>();
        List<NaruTask> tasks;
        try {
            tasks = new ArrayList<>(live.tasks());
        } catch (RuntimeException e) {
            return List.of();
        }
        tasks.sort(Comparator.comparingLong(NaruTask::id));
        for (NaruTask task : tasks) {
            if (task == null) continue;
            List<NaruMessage> history;
            try {
                history = task.history();
            } catch (RuntimeException e) {
                continue;
            }
            if (history != null && !history.isEmpty()) {
                out.add(new TaskMessages(task.id(), task.name(), history));
            }
        }
        return out;
    }

    /** Replay items for all tasks in history order. */
    public static List<NaruReplayItem> replay(NaruWorkspace workspace, String sessionId) {
        List<NaruReplayItem> out = new ArrayList<>();
        for (TaskMessages task : read(workspace, sessionId)) {
            out.addAll(NaruTranscriptReplay.replay(task.taskId(), task.messages()));
        }
        return out;
    }
}
