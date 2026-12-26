package net.thevpc.naru.impl.store;

import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.store.*;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class NaruSessionIntegrityTest {

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    private static NaruFileSessionStore store(NPath projectDir) {
        return new NaruFileSessionStore(new NaruStoreConfig(projectDir,
                projectDir.resolve(".naru"), NaruSessionScope.PRIVATE));
    }

    private static NaruSessionData data(String uuid) {
        return new NaruSessionData().uuid(uuid).name("saved")
                .creationInstant(Instant.now()).modificationInstant(Instant.now())
                .sessionDir("/tmp/p").workingDir("/tmp/p").env(Map.of());
    }

    @Test
    public void cleanSessionVerifiesAndCorruptDanglingReferenceIsReportedAndRepaired() {
        NPath dir = NPath.ofTempFolder("naru-integrity-" + System.nanoTime());
        NaruFileSessionStore store = store(dir);
        store.create(data("s1"), NaruSessionScope.PRIVATE);
        store.saveTask("s1", NaruSessionScope.PRIVATE,
                NaruTaskState.ofInline(1, NElementWithHistory(
                        NaruMessage.user("keep"), NaruMessage.user("lose"))));

        NaruSessionIntegrityReport clean = NaruSessionIntegrity.verify(store, "s1", NaruSessionScope.PRIVATE);
        assertTrue(clean.clean(), clean.summary());
        assertEquals(1, clean.tasksChecked());
        assertTrue(clean.summary().contains("ok"));

        // Simulate a store that lost one message file: the skeleton still names it.
        NPath historyDir = dir.resolve(".naru/local/sessions/s1/tasks/1/history");
        NPath toDelete = NaruFileIo.children(historyDir).stream()
                .filter(p -> p.name().endsWith(".tson")).findFirst().orElseThrow();
        toDelete.delete();
        NaruFileSessionStore reopened = store(dir);
        NaruSessionIntegrityReport damaged = NaruSessionIntegrity.verify(reopened, "s1", NaruSessionScope.PRIVATE);
        assertFalse(damaged.clean());
        assertTrue(damaged.issues().stream().anyMatch(i -> i.kind().equals("dangling_history_id")
                || i.kind().equals("history_count_mismatch")), damaged.issues().toString());

        NaruSessionIntegrityReport repaired = NaruSessionIntegrity.repair(reopened, "s1", NaruSessionScope.PRIVATE);
        assertEquals(1, repaired.tasksRepaired());
        assertTrue(repaired.clean(), repaired.issues().toString());
        List<NaruMessage> left = reopened.loadHistory("s1", NaruSessionScope.PRIVATE, 1);
        assertEquals(1, left.size(), "valid messages survive repair; only the dangling reference is dropped");
        assertTrue(NaruSessionIntegrity.verify(reopened, "s1", NaruSessionScope.PRIVATE).clean());
    }

    @Test
    public void missingSessionMetadataIsReported() {
        NPath dir = NPath.ofTempFolder("naru-integrity-missing-" + System.nanoTime());
        NaruFileSessionStore store = store(dir);
        NaruSessionIntegrityReport report = NaruSessionIntegrity.verify(store, "gone", NaruSessionScope.PRIVATE);
        assertFalse(report.clean());
        assertTrue(report.issues().stream().anyMatch(i -> i.kind().equals("missing_metadata")),
                report.issues().toString());
    }

    private static net.thevpc.nuts.elem.NElement NElementWithHistory(NaruMessage... messages) {
        var arr = net.thevpc.nuts.elem.NElement.ofArrayBuilder();
        for (NaruMessage m : messages) arr.add(m.toElement());
        return net.thevpc.nuts.elem.NElement.ofObjectBuilder()
                .set("id", 1L).set("name", "t1").set("history", arr.build()).build();
    }
}
