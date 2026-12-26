# Complete the message-store contract — done

Completed on 2026-12-26 (README required item).

## Shipped

- `NaruStoredMessage` now carries `createdAt` in addition to immutable id and
  `creationSequence`; a 3-arg constructor remains source-compatible for old stores.
- `NaruMessageStoreState` is the durable per-task sidecar metadata: creation timestamps,
  immutable creation sequences and idempotency-key bindings. File, JDBC and the generic
  `NaruSessionStore.tasks()` adapter all persist it (file: `message-meta.tson`; JDBC:
  `message-meta` record; older flat stores fall back to a skeleton field).
- `NaruMessageQuery` creation-range filters (`createdFrom`/`createdTo`) are enforced
  inclusively; roles and ranges combine while paging.
- `append(message, key)` and `insertAfter(id, message, key)` are idempotent: a repeated
  non-null key returns the original stored record without appending or moving history;
  keys and timestamps survive reopening the store/process.
- Creation sequence/identity is immutable across history reorder/insert; `insertAfter`
  places the new message at the requested history position while assigning the newest
  creation sequence.
- Message paging follows **history position order** (forward and backward), not file/id
  order, with keyset cursors: `nextCursor` is present only when more matching items exist;
  `previousCursor` is the first item; deleting the cursor message falls back to the
  immutable creation sequence so a traversal never restarts silently.
- Legacy inline-history tasks remain readable/queryable and are migrated by a save/repair;
  old flat `saveTask`/`saveHistory` methods remain compatible.
- Fixed `search()` to return a null next cursor on the final page.

## Tests

- `NaruFileSessionStoreTest` (23): idempotent append/insert across reopen, creation range
  filtering, position paging with reorder/insert and immutable sequences.
- `NaruJdbcDataStoreTest` (4): the same contract over JDBC/H2 plus reopen.
- `NaruFileJournalTest`, `NaruSessionIntegrityTest`: checkpoint replay and integrity still
  green with sidecar metadata.

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl modules/naru-store-file test` | **81 tests, green** |
| `mvn -o -B -ntp -pl modules/naru-store-jdbc test` | **4 tests, green** |
