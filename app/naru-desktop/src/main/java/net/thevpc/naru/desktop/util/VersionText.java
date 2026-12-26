package net.thevpc.naru.desktop.util;

import net.thevpc.naru.api.store.NaruRestoreResult;
import net.thevpc.naru.api.store.NaruSessionVersionStore;
import net.thevpc.naru.api.store.NaruVersionRef;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Text for the session History panel: compact list rows, the whole version detail with an optional
 * task-level diff against another version, and honest action outcomes.
 */
public final class VersionText {

    private static final DateTimeFormatter CLOCK =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private VersionText() {
    }

    public static String rowLabel(NaruVersionRef version) {
        if (version == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append('#').append(version.seq());
        if (version.isHead()) {
            sb.append("  HEAD");
        }
        if (version.label() != null && !version.label().isBlank()) {
            sb.append("  ").append(version.label());
        }
        if (version.reason() != null && !version.reason().isBlank()) {
            sb.append("  · ").append(singleLine(version.reason(), 60));
        }
        if (version.createdInstant() != null) {
            sb.append("  · ").append(CLOCK.format(version.createdInstant()));
        }
        return sb.toString();
    }

    public static String summary(List<NaruVersionRef> versions, NaruVersionRef head) {
        int n = versions == null ? 0 : versions.size();
        if (n == 0) {
            return "No committed versions";
        }
        return n + " version" + (n == 1 ? "" : "s")
                + (head == null ? "" : " · HEAD #" + head.seq());
    }

    /**
     * The selected version's metadata plus, when {@code compare} is set, its diff against that
     * version. A null diff with no error is the loading state ("comparing…"); a non-null error is
     * reported instead of pretending the versions are identical.
     */
    public static String detail(NaruVersionRef version, NaruVersionRef compare,
                                NaruRestoreResult.Diff diff, String error) {
        if (version == null) {
            return "Select a version to inspect it.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("%-12s #%d%s%n", "version", version.seq(), version.isHead() ? " (HEAD)" : ""));
        sb.append(String.format("%-12s %s%n", "label",
                version.label() == null || version.label().isBlank() ? "—" : version.label()));
        sb.append(String.format("%-12s %s%n", "reason",
                version.reason() == null || version.reason().isBlank() ? "—" : version.reason()));
        sb.append(String.format("%-12s %s%n", "created",
                version.createdInstant() == null ? "—" : STAMP.format(version.createdInstant())));
        sb.append(String.format("%-12s %s%n", "content",
                version.hash() == null ? "—" : version.hash()));
        if (compare == null) {
            sb.append("\nSelect a compare target to see a task-level diff.");
            return sb.toString();
        }
        sb.append('\n').append("Compare to #").append(compare.seq());
        if (compare.label() != null && !compare.label().isBlank()) {
            sb.append(" (").append(compare.label()).append(')');
        }
        sb.append('\n');
        if (error != null && !error.isBlank()) {
            sb.append("  diff unavailable: ").append(error).append('\n');
            return sb.toString();
        }
        if (diff == null) {
            sb.append("  comparing…\n");
            return sb.toString();
        }
        if (diff.isEmpty()) {
            sb.append("  no differences\n");
            return sb.toString();
        }
        if (!diff.added().isEmpty()) {
            sb.append("  added:\n");
            for (String item : diff.added()) {
                sb.append("    + ").append(item).append('\n');
            }
        }
        if (!diff.removed().isEmpty()) {
            sb.append("  removed:\n");
            for (String item : diff.removed()) {
                sb.append("    - ").append(item).append('\n');
            }
        }
        if (!diff.changed().isEmpty()) {
            sb.append("  changed:\n");
            for (Map.Entry<String, String> e : new TreeMap<>(diff.changed()).entrySet()) {
                sb.append("    ~ ").append(e.getKey()).append(" — ").append(e.getValue()).append('\n');
            }
        }
        return sb.toString();
    }

    public static String restoreOutcome(NaruRestoreResult result) {
        if (result == null) {
            return "Restore returned no result.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Restored #").append(result.version()).append(" — ")
                .append(result.tasksRestored()).append('/').append(result.tasksTotal())
                .append(" task").append(result.tasksTotal() == 1 ? "" : "s")
                .append(", ").append(result.messagesRestored()).append(" message")
                .append(result.messagesRestored() == 1 ? "" : "s");
        if (!result.isComplete()) {
            sb.append(result.problems().isEmpty() ? " (incomplete)" : " · " + result.problems().size() + " problem(s)");
        }
        return sb.toString();
    }

    public static String gcOutcome(NaruSessionVersionStore.NaruGcResult result) {
        if (result == null) {
            return "Clean returned no result.";
        }
        return "Cleaned " + result.versionsRemoved() + " version"
                + (result.versionsRemoved() == 1 ? "" : "s")
                + " · " + result.versionsKept() + " kept · "
                + result.bytesReclaimed() + " bytes reclaimed";
    }

    public static String compareName(NaruVersionRef version) {
        if (version == null) {
            return "—";
        }
        String base = "#" + version.seq();
        if (version.isHead()) {
            base += " HEAD";
        }
        if (version.label() != null && !version.label().isBlank()) {
            base += " · " + version.label();
        }
        return base;
    }

    private static String singleLine(String text, int max) {
        String flat = text.replace('\r', ' ').replace('\n', ' ').trim();
        return flat.length() <= max ? flat : flat.substring(0, max) + "…";
    }
}
