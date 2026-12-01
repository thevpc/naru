package net.thevpc.naru.impl.store;

import net.thevpc.naru.api.model.NaruMessage;
import net.thevpc.naru.api.store.NaruSessionConflictException;
import net.thevpc.naru.api.store.NaruSessionData;
import net.thevpc.naru.api.store.NaruSessionQuery;
import net.thevpc.naru.api.store.NaruSessionScope;
import net.thevpc.naru.api.store.NaruSessionStore;
import net.thevpc.naru.api.store.NaruStoreConfig;
import net.thevpc.naru.api.store.NaruTaskState;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * The write-ahead log replays what a crash kept off the disk.
 * <p>
 * A crash is played by damaging the files by hand and opening the folder again, as the next
 * process would: what the log holds must come back, what it does not must stay as it is.
 */
@Timeout(60)
public class NaruFileJournalTest {

    private static final NaruSessionScope PRIVATE = NaruSessionScope.PRIVATE;

    @BeforeAll
    public static void setUpWorkspace() {
        Nuts.require();
    }

    private static Path folder() throws Exception {
        return Files.createTempDirectory("naru-journal-");
    }

    private static String read(Path p) throws Exception {
        return Files.readString(p, StandardCharsets.UTF_8);
    }

    @Test
    public void aWriteLostFromTheDiskComesBackFromItsRecord() throws Exception {
        Path dir = folder();
        Path file = dir.resolve("tasks/1/task.tson");
        NaruFileJournal journal = NaruFileJournal.open(dir);
        journal.write(file, "v1".getBytes(StandardCharsets.UTF_8));
        journal.write(file, "v2".getBytes(StandardCharsets.UTF_8));
        journal.sync();

        // the rename reached the disk, the data did not
        Files.write(file, new byte[0]);

        NaruFileJournal.open(dir);
        Assertions.assertEquals("v2", read(file), "the last record of a file wins");
        Assertions.assertEquals(0, Files.size(dir.resolve(NaruFileJournal.FILE_NAME)),
                "a replayed log has nothing left to give");
    }

    @Test
    public void aTornLastRecordIsIgnoredAndTheOnesBeforeItStillApply() throws Exception {
        Path dir = folder();
        Path kept = dir.resolve("session.tson");
        NaruFileJournal journal = NaruFileJournal.open(dir);
        journal.write(kept, "synced".getBytes(StandardCharsets.UTF_8));
        journal.sync();
        // a record cut short by the crash: a length that promises more than is there
        Files.write(dir.resolve(NaruFileJournal.FILE_NAME), new byte[]{0, 0, 1, 0, 1, 2, 3},
                StandardOpenOption.APPEND);
        Files.delete(kept);

        NaruFileJournal.open(dir);
        Assertions.assertEquals("synced", read(kept));
    }

    @Test
    public void aLoggedDeleteReplaysAsADelete() throws Exception {
        Path dir = folder();
        Path file = dir.resolve("routines/r.tson");
        NaruFileJournal journal = NaruFileJournal.open(dir);
        journal.write(file, "routine".getBytes(StandardCharsets.UTF_8));
        journal.delete(file);
        journal.sync();

        NaruFileJournal.open(dir);
        Assertions.assertFalse(Files.exists(file), "replaying the write must not resurrect a deleted file");
    }

    @Test
    public void aCheckpointEmptiesTheLog() throws Exception {
        Path dir = folder();
        NaruFileJournal journal = NaruFileJournal.open(dir);
        journal.write(dir.resolve("a.tson"), "a".getBytes(StandardCharsets.UTF_8));
        journal.checkpoint();
        Path log = dir.resolve(NaruFileJournal.FILE_NAME);
        Assertions.assertTrue(!Files.exists(log) || Files.size(log) == 0, "the checkpointed records are gone");
        Assertions.assertFalse(Files.exists(dir.resolve(NaruFileJournal.OLD_FILE_NAME)));
        Assertions.assertFalse(journal.isDirty());

        // writes after a checkpoint go to a fresh log, and replay from it
        journal.write(dir.resolve("a.tson"), "b".getBytes(StandardCharsets.UTF_8));
        journal.sync();
        Files.write(dir.resolve("a.tson"), new byte[0]);
        NaruFileJournal.open(dir);
        Assertions.assertEquals("b", read(dir.resolve("a.tson")));
    }

    /**
     * A crash during a checkpoint leaves the rotated log and the current one: the rotated one
     * is older, so a file in both ends up with the current log's content.
     */
    @Test
    public void aCheckpointCutShortReplaysTheOldLogThenTheCurrentOne() throws Exception {
        Path olderSource = folder();
        NaruFileJournal older = NaruFileJournal.open(olderSource);
        older.write(olderSource.resolve("a.tson"), "v1".getBytes(StandardCharsets.UTF_8));
        older.write(olderSource.resolve("only-old.tson"), "kept".getBytes(StandardCharsets.UTF_8));
        Path newerSource = folder();
        NaruFileJournal newer = NaruFileJournal.open(newerSource);
        newer.write(newerSource.resolve("a.tson"), "v2".getBytes(StandardCharsets.UTF_8));

        Path dir = folder();
        Files.copy(olderSource.resolve(NaruFileJournal.FILE_NAME), dir.resolve(NaruFileJournal.OLD_FILE_NAME));
        Files.copy(newerSource.resolve(NaruFileJournal.FILE_NAME), dir.resolve(NaruFileJournal.FILE_NAME));

        NaruFileJournal.open(dir);
        Assertions.assertEquals("v2", read(dir.resolve("a.tson")));
        Assertions.assertEquals("kept", read(dir.resolve("only-old.tson")));
        Assertions.assertFalse(Files.exists(dir.resolve(NaruFileJournal.OLD_FILE_NAME)));
    }

    @Test
    public void replayRestoresALargeRecordAndTheRecordAfterIt(@TempDir Path dir) throws Exception {
        Path large = dir.resolve("large.tson");
        Path small = dir.resolve("small.tson");
        NaruFileJournal journal = NaruFileJournal.open(dir);
        byte[] payload = new byte[64 << 20];
        payload[payload.length - 1] = 42;
        journal.write(large, payload);
        journal.write(small, "after".getBytes(StandardCharsets.UTF_8));
        journal.sync();
        Files.delete(large);
        Files.delete(small);

        NaruFileJournal.open(dir);
        Assertions.assertEquals(payload.length, Files.size(large));
        try (var in = Files.newInputStream(large)) {
            in.skipNBytes(payload.length - 1L);
            Assertions.assertEquals(42, in.read());
        }
        Assertions.assertEquals("after", read(small));
    }

    @Test
    public void theStoreRecoversAHeaderFromOnlyTheRotatedJournal(@TempDir Path project) throws Exception {
        NaruFileSessionStore store = sessionStore(project);
        store.create(new NaruSessionData().uuid("s").name("saved"), PRIVATE);
        Path dir = NaruFileIo.path(store.rootOf(PRIVATE).resolve("s"));
        Files.move(dir.resolve(NaruFileJournal.FILE_NAME), dir.resolve(NaruFileJournal.OLD_FILE_NAME));
        Files.delete(dir.resolve("session.tson"));

        NaruFileSessionStore.forgetOpenJournals();
        Assertions.assertEquals("saved", sessionStore(project).loadData("s", PRIVATE).get().name());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void metadataWritesCheckTheRecoveredVersion(boolean reassign, @TempDir Path project) throws Exception {
        NaruFileSessionStore store = sessionStore(project);
        store.create(new NaruSessionData().uuid("s").name("before"), PRIVATE);
        Path header = NaruFileIo.path(store.rootOf(PRIVATE).resolve("s/session.tson"));
        byte[] staleHeader = Files.readAllBytes(header);
        store.compareAndSetData(new NaruSessionData().uuid("s").name("committed"), PRIVATE, 0);
        Files.write(header, staleHeader);

        NaruFileSessionStore.forgetOpenJournals();
        NaruFileSessionStore next = sessionStore(project);
        if (reassign) {
            Assertions.assertThrows(NaruSessionConflictException.class,
                    () -> next.reassignProject("s", PRIVATE, 0, "another-project"));
        } else {
            Assertions.assertThrows(NaruSessionConflictException.class,
                    () -> next.compareAndSetData(new NaruSessionData().uuid("s").name("stale"), PRIVATE, 0));
        }
        Assertions.assertEquals("committed", next.loadData("s", PRIVATE).get().name());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void sessionCatalogsRecoverMissingHeaders(boolean query, @TempDir Path project) throws Exception {
        NaruFileSessionStore store = sessionStore(project);
        store.create(new NaruSessionData().uuid("s").name("saved"), PRIVATE);
        Files.delete(NaruFileIo.path(store.rootOf(PRIVATE).resolve("s/session.tson")));

        NaruFileSessionStore.forgetOpenJournals();
        NaruFileSessionStore next = sessionStore(project);
        if (query) {
            Assertions.assertEquals(List.of("s"), next.findByQuery(NaruSessionQuery.first())
                    .items().stream().map(s -> s.uuid()).toList());
        } else {
            Assertions.assertEquals(List.of("s"), next.list(PRIVATE).stream().map(s -> s.uuid()).toList());
        }
    }

    @Test
    public void createIfAbsentDoesNotReplaceARecoverableSession(@TempDir Path project) throws Exception {
        NaruFileSessionStore store = sessionStore(project);
        store.create(new NaruSessionData().uuid("s").name("saved"), PRIVATE);
        Files.delete(NaruFileIo.path(store.rootOf(PRIVATE).resolve("s/session.tson")));

        NaruFileSessionStore.forgetOpenJournals();
        NaruFileSessionStore next = sessionStore(project);
        Assertions.assertFalse(next.createIfAbsent(new NaruSessionData().uuid("s").name("replacement"), PRIVATE));
        Assertions.assertEquals("saved", next.loadData("s", PRIVATE).get().name());
    }

    @Test
    public void scopeLookupRecoversAMissingHeader(@TempDir Path project) throws Exception {
        NaruFileSessionStore store = sessionStore(project);
        store.create(new NaruSessionData().uuid("s").name("saved"), NaruSessionScope.PUBLIC);
        Files.delete(NaruFileIo.path(store.rootOf(NaruSessionScope.PUBLIC).resolve("s/session.tson")));

        NaruFileSessionStore.forgetOpenJournals();
        Assertions.assertEquals(NaruSessionScope.PUBLIC, sessionStore(project).scopeOf("s").get());
    }

    @Test
    public void appendingToATaskReplaysItsLogBeforeChoosingTheNextId(@TempDir Path project) throws Exception {
        NaruFileSessionStore store = sessionStore(project);
        store.create(new NaruSessionData().uuid("s").name("s"), PRIVATE);
        NElement skeleton = NElement.ofObjectBuilder().set("id", 1L).set("name", "task-1").build();
        List<String> ids = store.saveTaskAndGetHistoryIds("s", PRIVATE,
                NaruTaskState.of(1, skeleton, List.of(), List.of(NaruMessage.user("hello"))));
        Path task = NaruFileIo.path(store.rootOf(PRIVATE).resolve("s/tasks/1"));
        Files.delete(task.resolve("task.tson"));
        Files.delete(task.resolve("history").resolve("next-id"));
        Files.delete(task.resolve("history").resolve(ids.get(0) + ".tson"));

        NaruFileSessionStore.forgetOpenJournals();
        NaruFileSessionStore next = sessionStore(project);
        next.appendHistory("s", PRIVATE, 1, skeleton, ids, List.of(NaruMessage.assistant("hi")));

        Assertions.assertEquals(List.of("hello", "hi"),
                next.loadHistory("s", PRIVATE, 1).stream().map(NaruMessage::getFilteredContent).toList());
    }

    @Test
    public void savingHistoryReplaysTheLogBeforeReadingTheSkeletonItRewrites(@TempDir Path project) throws Exception {
        NaruFileSessionStore store = sessionStore(project);
        store.create(new NaruSessionData().uuid("s").name("s"), PRIVATE);
        NElement skeleton = NElement.ofObjectBuilder().set("id", 1L).set("name", "task-1").build();
        store.saveTaskAndGetHistoryIds("s", PRIVATE,
                NaruTaskState.of(1, skeleton, List.of(), List.of(NaruMessage.user("one"))));
        Path task = NaruFileIo.path(store.rootOf(PRIVATE).resolve("s/tasks/1"));
        Files.delete(task.resolve("task.tson"));

        NaruFileSessionStore.forgetOpenJournals();
        NaruFileSessionStore next = sessionStore(project);
        next.saveHistory("s", PRIVATE, 1,
                List.of(NaruMessage.user("one"), NaruMessage.assistant("two")));

        NaruTaskState back = next.loadTask("s", PRIVATE, 1).get();
        Assertions.assertEquals("task-1",
                back.skeleton().asObject().get().getStringValue("name").orNull());
        Assertions.assertEquals(List.of("one", "two"),
                back.history().stream().map(NaruMessage::getFilteredContent).toList());
    }

    private static NaruFileSessionStore sessionStore(Path project) {
        NPath path = NPath.of(project);
        return new NaruFileSessionStore(new NaruStoreConfig(path, path.resolve(".naru"), PRIVATE,
                Map.of("sync", "always")));
    }

    @Test
    public void theStoreRecoversALostMessageBeforeItIsRead() throws Exception {
        NPath project = NPath.ofTempFolder("naru-journal-store-" + System.nanoTime());
        NaruStoreConfig config = new NaruStoreConfig(project, project.resolve(".naru"), NaruSessionScope.PRIVATE);
        // a long interval: only the explicit sync below makes anything durable
        System.setProperty("naru.store.sync", "60s");
        String uuid = UUID.randomUUID().toString();
        try {
            NaruSessionStore store = new NaruFileSessionStore(config);
            store.create(new NaruSessionData().uuid(uuid).name("s"), NaruSessionScope.PRIVATE);
            NElement skeleton = NElement.ofObjectBuilder().set("id", 1L).build();
            List<String> ids = store.saveTaskAndGetHistoryIds(uuid, NaruSessionScope.PRIVATE,
                    NaruTaskState.of(1, skeleton, List.of(), List.of(NaruMessage.user("hello"))));
            store.appendHistory(uuid, NaruSessionScope.PRIVATE, 1, skeleton, ids,
                    List.of(NaruMessage.assistant("hi there")));
            store.sync(uuid, NaruSessionScope.PRIVATE);

            // the power goes: the last message file is there by name, empty
            Path history = NaruFileIo.path(project.resolve(".naru/local/sessions").resolve(uuid))
                    .resolve("tasks/1/history");
            Path last;
            try (Stream<Path> files = Files.list(history)) {
                last = files.filter(p -> p.getFileName().toString().endsWith(".tson")).sorted()
                        .reduce((a, b) -> b).orElseThrow();
            }
            Files.write(last, new byte[0]);

            // the next process opens the same store, knowing nothing of this one's logs
            NaruFileSessionStore.forgetOpenJournals();
            NaruSessionStore next = new NaruFileSessionStore(config);
            List<NaruMessage> back = next.loadHistory(uuid, NaruSessionScope.PRIVATE, 1);
            Assertions.assertEquals(List.of("hello", "hi there"),
                    back.stream().map(NaruMessage::getFilteredContent).toList());
        } finally {
            System.clearProperty("naru.store.sync");
        }
    }

    @Test
    public void theSyncPolicyParses() {
        Assertions.assertEquals(200, NaruFileSessionStore.parseSyncPolicy(null));
        Assertions.assertEquals(0, NaruFileSessionStore.parseSyncPolicy("always"));
        Assertions.assertEquals(50, NaruFileSessionStore.parseSyncPolicy("50ms"));
        Assertions.assertEquals(2000, NaruFileSessionStore.parseSyncPolicy("2s"));
        Assertions.assertThrows(IllegalArgumentException.class, () -> NaruFileSessionStore.parseSyncPolicy("soon"));
    }
}
