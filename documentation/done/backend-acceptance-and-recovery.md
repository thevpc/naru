# Backend acceptance coverage and checkpoint recovery — done

Completed on 2026-12-26 (README required items).

## Backend acceptance coverage

`NaruBackendAcceptanceTest` adds the matrix beyond the existing handle tests:
- multiple waiting tasks answered individually by request id, one-shot completion;
- live-resource pinning and restartable lazy wake behavior;
- concurrent metadata compare-and-set updates (4 threads × 10 wins, zero lost updates);
- concurrent queued turn submissions under `QUEUE` (all complete without loss or duplicate);
- listener event sequence ordering (strictly increasing);
- existing `NaruSessionHandleTurnTest` covers hibernate/wake round trips, save-window
  submit, capacity eviction, pooled turns, idempotency, queue, INTERRUPT and disconnect.
- Legacy session loading: `NaruCheckpointRecoveryTest` loads/queries an old inline-history
  task and migrates it through integrity repair; `NaruFileJournalTest` covers log recovery
  and missing headers/counters.

## Checkpoint recovery proofs

- Added a package-private `NaruFileSessionStore.checkpointHook` test seam invoked between
  checkpoint pieces (`append:after-messages`, `append:before-skeleton`,
  `save:before-skeleton`, `saveTask:before-skeleton`).
- `NaruCheckpointRecoveryTest` (3):
  - crash after writing messages before skeleton commit: old skeleton remains readable,
    integrity reports no dangling references, next append succeeds;
  - crash before metadata update: committed task remains valid and clean;
  - legacy inline-history task verifies clean, queries in position order, and repair
    migrates it to split message files without breaking reload compatibility.
- `NaruSessionIntegrity` no longer reports legacy inline bodies (no ids yet) as a count
  mismatch.

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl core/naru-impl -Dtest=NaruBackendAcceptanceTest test` | **6 tests, green** |
| `mvn -o -B -ntp -pl modules/naru-store-file test` | **81 tests, green** |
