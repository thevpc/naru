package net.thevpc.naru.api.store;

import net.thevpc.nuts.elem.NArrayElementBuilder;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NObjectElementBuilder;
import net.thevpc.nuts.elem.NToElement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Result of checking one stored session for structural integrity. */
public final class NaruSessionIntegrityReport implements NToElement {

    public record Issue(String kind, long taskId, String messageId, String detail) {
        public Issue {
            kind = kind == null ? "issue" : kind;
            detail = detail == null ? "" : detail;
        }

        public NElement toElement() {
            NObjectElementBuilder o = NObjectElementBuilder.of()
                    .set("kind", kind)
                    .set("taskId", taskId)
                    .set("detail", detail);
            if (messageId != null && !messageId.isBlank()) o.set("messageId", messageId);
            return o.build();
        }
    }

    private final String uuid;
    private final NaruSessionScope scope;
    private final int tasksChecked;
    private final int tasksRepaired;
    private final List<Issue> issues;

    public NaruSessionIntegrityReport(String uuid, NaruSessionScope scope, int tasksChecked,
                                      int tasksRepaired, List<Issue> issues) {
        this.uuid = uuid;
        this.scope = scope;
        this.tasksChecked = tasksChecked;
        this.tasksRepaired = tasksRepaired;
        this.issues = issues == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(issues));
    }

    public String uuid() { return uuid; }
    public NaruSessionScope scope() { return scope; }
    public int tasksChecked() { return tasksChecked; }
    public int tasksRepaired() { return tasksRepaired; }
    public List<Issue> issues() { return issues; }
    public boolean clean() { return issues.isEmpty(); }

    public String summary() {
        StringBuilder sb = new StringBuilder();
        if (clean()) {
            sb.append("session ").append(uuid).append(" ok (")
                    .append(tasksChecked).append(" task(s) checked");
            if (tasksRepaired > 0) sb.append(", ").append(tasksRepaired).append(" repaired");
            sb.append(')');
        } else {
            sb.append("session ").append(uuid).append(": ")
                    .append(issues.size()).append(" issue(s)");
        }
        return sb.toString();
    }

    @Override
    public NElement toElement() {
        NObjectElementBuilder o = NObjectElementBuilder.of()
                .set("uuid", uuid)
                .set("scope", scope == null ? null : scope.name())
                .set("clean", clean())
                .set("tasksChecked", tasksChecked)
                .set("tasksRepaired", tasksRepaired);
        NArrayElementBuilder arr = NElement.ofArrayBuilder();
        for (Issue i : issues) arr.add(i.toElement());
        o.set("issues", arr.build());
        return o.build();
    }
}
