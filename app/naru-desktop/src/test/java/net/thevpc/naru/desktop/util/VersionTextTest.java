package net.thevpc.naru.desktop.util;

import net.thevpc.naru.api.store.NaruRestoreResult;
import net.thevpc.naru.api.store.NaruSessionVersionStore;
import net.thevpc.naru.api.store.NaruVersionRef;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionTextTest {

    private static NaruVersionRef version(long seq, String label, String reason, boolean head) {
        return new NaruVersionRef(seq, "hash-" + seq, Instant.parse("2026-12-26T10:00:0" + seq + "Z"),
                reason, label, head);
    }

    @Test
    void rowAndDetailExposeHeadLabelReasonAndTaskDiff() {
        NaruVersionRef head = version(2, "two", "progress", true);
        NaruVersionRef base = version(1, "one", "baseline", false);
        String row = VersionText.rowLabel(head);
        assertTrue(row.contains("#2"), row);
        assertTrue(row.contains("HEAD"), row);
        assertTrue(row.contains("two"), row);
        assertTrue(row.contains("progress"), row);

        NaruRestoreResult.Diff diff = new NaruRestoreResult.Diff("1", "2");
        diff.added().add("task 7");
        diff.removed().add("task 3");
        diff.changed().put("task 6", "history 1 -> 2");
        String detail = VersionText.detail(head, base, diff, null);
        assertTrue(detail.contains("version      #2 (HEAD)"), detail);
        assertTrue(detail.contains("Compare to #1 (one)"), detail);
        assertTrue(detail.contains("+ task 7"), detail);
        assertTrue(detail.contains("- task 3"), detail);
        assertTrue(detail.contains("~ task 6 — history 1 -> 2"), detail);

        NaruRestoreResult.Diff empty = new NaruRestoreResult.Diff("1", "1");
        assertTrue(VersionText.detail(head, base, empty, null).contains("no differences"));
        assertTrue(VersionText.detail(head, base, null, "boom").contains("diff unavailable: boom"),
                "a failed diff is reported, not misread as identical versions");
    }

    @Test
    void summariesAndOutcomesReportWhatHappened() {
        NaruVersionRef head = version(2, null, null, true);
        assertTrue(VersionText.summary(List.of(head, version(1, null, null, false)), head)
                .contains("2 versions · HEAD #2"));
        assertTrue(VersionText.summary(List.of(), null).contains("No committed versions"));

        NaruRestoreResult restored = new NaruRestoreResult("1", 1, 1, 3, List.of());
        assertTrue(VersionText.restoreOutcome(restored).contains("Restored #1"), VersionText.restoreOutcome(restored));
        assertTrue(VersionText.restoreOutcome(restored).contains("3 messages"));
        NaruSessionVersionStore.NaruGcResult gc =
                new NaruSessionVersionStore.NaruGcResult(2, 3, 4096);
        assertTrue(VersionText.gcOutcome(gc).contains("Cleaned 2 versions"),
                VersionText.gcOutcome(gc));
    }
}
