package net.thevpc.naru.impl.store;

import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.store.NaruSessionData;
import net.thevpc.naru.api.store.NaruSessionIntegrity;
import net.thevpc.naru.api.store.NaruSessionIntegrityReport;
import net.thevpc.naru.api.store.NaruSessionScope;
import net.thevpc.naru.api.store.NaruSessionStore;
import net.thevpc.naru.api.store.NaruStoreConfig;
import net.thevpc.naru.api.store.NaruTaskState;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementWriter;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;

/**
 * Crashes injected between checkpoint pieces must leave the previous committed skeleton valid:
 * a missing message write or an interrupted skeleton update never dangles a reference, and a
 * legacy inline-history session remains loadable and migratable.
 */
@Timeout(60)
public class NaruCheckpointRecoveryTest {
    @BeforeAll
    static void require() {
        Nuts.require();
    }

    private static NaruFileSessionStore newStore(NPath dir) {
        return new NaruFileSessionStore(new NaruStoreConfig(dir, dir.resolve(".naru"),
                NaruSessionScope.PRIVATE));
    }

    private static NaruTaskState state(List<NaruMessage> history) {
        return NaruTaskState.ofInline(1, NElement.ofObjectBuilder().set("id", 1L).set("name", "chat")
                .set("history", NElement.ofArray(history.stream().map(NaruMessage::toElement).toArray(NElement[]::new)))
                .build());
    }

    @Test
    public void interruptedAppendKeepsPreviousSkeletonReadableAndRepairable() {
        NPath dir = NPath.ofTempFolder("naru-cp-recover-" + System.nanoTime());
        NaruFileSessionStore store = newStore(dir);
        store.create(new NaruSessionData().uuid("s1").name("s1"), NaruSessionScope.PRIVATE);
        List<String> ids = store.saveTaskAndGetHistoryIds("s1", NaruSessionScope.PRIVATE,
                state(List.of(NaruMessage.user("first"))));

        NaruFileSessionStore.checkpointHook = point -> {
            if ("append:before-skeleton".equals(point)) throw new IllegalStateException("injected crash");
        };
        try {
            Assertions.assertThrows(IllegalStateException.class, () ->
                    store.appendHistory("s1", NaruSessionScope.PRIVATE, 1,
                            NElement.ofObjectBuilder().set("id", 1L).build(), ids,
                            List.of(NaruMessage.assistant("second"))));
        } finally {
            NaruFileSessionStore.checkpointHook = null;
        }
        NaruFileSessionStore.forgetOpenJournals();

        NaruFileSessionStore reopened = newStore(dir);
        Assertions.assertEquals(List.of("first"),
                reopened.loadHistory("s1", NaruSessionScope.PRIVATE, 1).stream()
                        .map(NaruMessage::getFilteredContent).toList(),
                "the old skeleton still names only the committed message");
        NaruSessionIntegrityReport report = NaruSessionIntegrity.verify(reopened, "s1", NaruSessionScope.PRIVATE);
        Assertions.assertTrue(report.issues().isEmpty(), report.issues().toString());

        List<String> nextIds = reopened.appendHistory("s1", NaruSessionScope.PRIVATE, 1,
                NElement.ofObjectBuilder().set("id", 1L).build(), ids,
                List.of(NaruMessage.assistant("third")));
        Assertions.assertEquals(2, nextIds.size());
        Assertions.assertEquals(List.of("first", "third"),
                reopened.loadHistory("s1", NaruSessionScope.PRIVATE, 1).stream()
                        .map(NaruMessage::getFilteredContent).toList());
        Assertions.assertTrue(NaruSessionIntegrity.verify(reopened, "s1", NaruSessionScope.PRIVATE).issues().isEmpty());
    }

    @Test
    public void interruptedMessageWriteBeforeMetadataLeavesValidCommittedState() {
        NPath dir = NPath.ofTempFolder("naru-cp-recover2-" + System.nanoTime());
        NaruFileSessionStore store = newStore(dir);
        store.create(new NaruSessionData().uuid("s2").name("s2"), NaruSessionScope.PRIVATE);
        List<String> ids = store.saveTaskAndGetHistoryIds("s2", NaruSessionScope.PRIVATE,
                state(List.of(NaruMessage.user("a"))));
        NaruFileSessionStore.checkpointHook = point -> {
            if ("append:after-messages".equals(point)) throw new IllegalStateException("injected crash");
        };
        try {
            Assertions.assertThrows(IllegalStateException.class, () ->
                    store.appendHistory("s2", NaruSessionScope.PRIVATE, 1,
                            NElement.ofObjectBuilder().set("id", 1L).build(), ids,
                            List.of(NaruMessage.assistant("b"))));
        } finally {
            NaruFileSessionStore.checkpointHook = null;
        }
        NaruFileSessionStore.forgetOpenJournals();
        NaruFileSessionStore reopened = newStore(dir);
        Assertions.assertEquals(List.of("a"),
                reopened.loadTask("s2", NaruSessionScope.PRIVATE, 1).get().history().stream()
                        .map(NaruMessage::getFilteredContent).toList());
        Assertions.assertTrue(NaruSessionIntegrity.verify(reopened, "s2", NaruSessionScope.PRIVATE).issues().isEmpty());
    }

    @Test
    public void legacyInlineHistoryLoadsQueriesAndMigratesOnRepair() {
        NPath dir = NPath.ofTempFolder("naru-cp-legacy-" + System.nanoTime());
        NaruFileSessionStore store = newStore(dir);
        store.create(new NaruSessionData().uuid("legacy").name("legacy"), NaruSessionScope.PRIVATE);
        NPath taskDir = dir.resolve(".naru/local/sessions/legacy/tasks/1");
        taskDir.mkdirs();
        NElement inline = NElement.ofObjectBuilder()
                .set("id", 1L)
                .set("name", "old-chat")
                .set("history", NElement.ofArray(
                        NaruMessage.user("old question").toElement(),
                        NaruMessage.assistant("old answer").toElement()))
                .build();
        taskDir.resolve("task.tson").writeString(NElementWriter.ofTson().formatPlain(inline));

        NaruFileSessionStore.forgetOpenJournals();
        NaruFileSessionStore reopened = newStore(dir);
        NaruTaskState loaded = reopened.loadTask("legacy", NaruSessionScope.PRIVATE, 1).get();
        Assertions.assertEquals(List.of("old question", "old answer"),
                loaded.history().stream().map(NaruMessage::getFilteredContent).toList());
        Assertions.assertEquals(2, reopened.queryMessages("legacy", NaruSessionScope.PRIVATE, 1,
                new net.thevpc.naru.api.store.NaruMessageQuery(null,
                        net.thevpc.naru.api.store.NaruMessageQueryDirection.FORWARD, 10,
                        java.util.Set.of(), null, null)).items().size());
        Assertions.assertTrue(NaruSessionIntegrity.verify(reopened, "legacy", NaruSessionScope.PRIVATE)
                .issues().isEmpty(), NaruSessionIntegrity.verify(reopened, "legacy", NaruSessionScope.PRIVATE).issues().toString());

        NaruSessionIntegrityReport repaired = NaruSessionIntegrity.repair(reopened, "legacy", NaruSessionScope.PRIVATE);
        Assertions.assertEquals(1, repaired.tasksRepaired());
        Assertions.assertTrue(NaruSessionIntegrity.verify(reopened, "legacy", NaruSessionScope.PRIVATE)
                .issues().isEmpty());
        NaruFileSessionStore.forgetOpenJournals();
        NaruFileSessionStore migrated = newStore(dir);
        Assertions.assertEquals(List.of("old question", "old answer"),
                migrated.loadHistory("legacy", NaruSessionScope.PRIVATE, 1).stream()
                        .map(NaruMessage::getFilteredContent).toList());
    }
}
