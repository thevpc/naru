package net.thevpc.naru.api.task;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.scheduler.NaruTaskStatus;
import net.thevpc.nuts.elem.NArrayElementBuilder;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;
import net.thevpc.nuts.elem.NToElement;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read-only run tree/trace snapshot for CLI, desktop and diagnostics. */
public final class NaruRunTrace implements NToElement {

    public static final class Node implements NToElement {
        private final long taskId;
        private final long parentId;
        private final String name;
        private final NaruTaskStatus status;
        private final String model;
        private final boolean held;
        private final boolean foreground;
        private final boolean conversation;
        private final Instant created;
        private final Instant ended;
        private final String error;
        private final int historyMessages;
        private final int toolCalls;
        private final List<Node> children = new ArrayList<>();

        Node(long taskId, long parentId, String name, NaruTaskStatus status, String model,
             boolean held, boolean foreground, boolean conversation, Instant created,
             Instant ended, String error, int historyMessages, int toolCalls) {
            this.taskId = taskId;
            this.parentId = parentId;
            this.name = name;
            this.status = status;
            this.model = model;
            this.held = held;
            this.foreground = foreground;
            this.conversation = conversation;
            this.created = created;
            this.ended = ended;
            this.error = error;
            this.historyMessages = historyMessages;
            this.toolCalls = toolCalls;
        }

        public long taskId() { return taskId; }
        public long parentId() { return parentId; }
        public String name() { return name; }
        public NaruTaskStatus status() { return status; }
        public String model() { return model; }
        public boolean held() { return held; }
        public boolean foreground() { return foreground; }
        public boolean conversation() { return conversation; }
        public Instant created() { return created; }
        public Instant ended() { return ended; }
        public String error() { return error; }
        public int historyMessages() { return historyMessages; }
        public int toolCalls() { return toolCalls; }
        public List<Node> children() { return children; }

        @Override
        public NElement toElement() {
            NObjectElementBuilder o = NObjectElementBuilder.of()
                    .set("taskId", taskId)
                    .set("parentId", parentId)
                    .set("name", name)
                    .set("status", status == null ? null : status.name())
                    .set("model", model)
                    .set("held", held)
                    .set("foreground", foreground)
                    .set("conversation", conversation)
                    .set("historyMessages", historyMessages)
                    .set("toolCalls", toolCalls);
            if (created != null) o.set("created", created.toString());
            if (ended != null) o.set("ended", ended.toString());
            if (error != null) o.set("error", error);
            NArrayElementBuilder kids = NElement.ofArrayBuilder();
            for (Node c : children) kids.add(c.toElement());
            o.set("children", kids.build());
            return o.build();
        }
    }

    private final List<Node> roots;
    private final List<Node> all;
    private final Instant capturedAt;

    private NaruRunTrace(List<Node> roots, List<Node> all, Instant capturedAt) {
        this.roots = roots;
        this.all = all;
        this.capturedAt = capturedAt;
    }

    public List<Node> roots() { return roots; }
    public List<Node> all() { return all; }
    public Instant capturedAt() { return capturedAt; }

    public Node find(long taskId) {
        for (Node n : all) if (n.taskId == taskId) return n;
        return null;
    }

    public String formatPlain() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < roots.size(); i++) {
            format(roots.get(i), 0, sb);
        }
        return sb.toString();
    }

    public String formatPlain(Node node) {
        if (node == null) return "";
        StringBuilder sb = new StringBuilder();
        format(node, 0, sb);
        return sb.toString();
    }

    private void format(Node n, int depth, StringBuilder sb) {
        for (int i = 0; i < depth; i++) sb.append("  ");
        sb.append("#").append(n.taskId);
        sb.append(" ").append(n.name == null || n.name.isBlank() ? "task" : n.name);
        sb.append(" [").append(n.status == null ? "UNKNOWN" : n.status.name()).append("]");
        if (n.foreground) sb.append(" F");
        if (n.held) sb.append(" H");
        if (n.model != null && !n.model.isBlank()) sb.append(" model=").append(n.model);
        sb.append(" history=").append(n.historyMessages).append(" tools=").append(n.toolCalls);
        if (n.ended != null && n.created != null) {
            sb.append(" ran=").append(Duration.between(n.created, n.ended).toMillis()).append("ms");
        } else if (n.created != null) {
            sb.append(" age=").append(Duration.between(n.created, Instant.now()).toMillis()).append("ms");
        }
        if (n.error != null && !n.error.isBlank()) sb.append(" error=").append(n.error);
        sb.append('\n');
        for (Node c : n.children) format(c, depth + 1, sb);
    }

    public static NaruRunTrace snapshot(NaruSession session) {
        Map<Long, Node> nodes = new LinkedHashMap<>();
        List<Node> all = new ArrayList<>();
        if (session != null) {
            try {
                List<NaruTask> tasks = new ArrayList<>(session.tasks());
                tasks.sort(Comparator.comparingLong(NaruTask::id));
                for (NaruTask t : tasks) {
                    try {
                        long id = t.id();
                        long parentId = t.parentId();
                        String name = t.name();
                        NaruTaskStatus status = t.status();
                        String model = null;
                        try {
                            if (t.model() != null) model = t.model().key().toString();
                        } catch (RuntimeException ignored) {
                        }
                        boolean held = t.isHeld();
                        boolean fg = t.isFg();
                        boolean conv = t.isConversation();
                        Instant created = t.creationTime();
                        Instant ended = t.endTime().orNull();
                        String error = t.error().orNull();
                        int history = 0;
                        int tools = 0;
                        try {
                            List<NaruMessage> messages = t.history();
                            if (messages != null) {
                                history = messages.size();
                                for (NaruMessage m : messages) {
                                    if (m != null && m.getToolCalls() != null) tools += m.getToolCalls().size();
                                }
                            }
                        } catch (RuntimeException ignored) {
                        }
                        Node n = new Node(id, parentId, name, status, model, held, fg, conv,
                                created, ended, error, history, tools);
                        nodes.put(id, n);
                        all.add(n);
                    } catch (RuntimeException ignored) {
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
        List<Node> roots = new ArrayList<>();
        for (Node n : all) {
            Node parent = n.parentId == n.taskId ? null : nodes.get(n.parentId);
            if (parent != null) parent.children.add(n); else roots.add(n);
        }
        for (Node n : all) n.children.sort(Comparator.comparingLong(x -> x.taskId));
        return new NaruRunTrace(roots, all, Instant.now());
    }

    @Override
    public NElement toElement() {
        NObjectElementBuilder o = NObjectElementBuilder.of()
                .set("capturedAt", capturedAt.toString())
                .set("nodeCount", all.size());
        NArrayElementBuilder rootsEl = NElement.ofArrayBuilder();
        for (Node r : roots) rootsEl.add(r.toElement());
        o.set("roots", rootsEl.build());
        return o.build();
    }
}
