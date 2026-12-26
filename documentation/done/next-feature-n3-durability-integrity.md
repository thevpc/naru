# N3 Backend durability and recovery hardening — done (verification/repair slice)

Moved out of `todo/todo-next-features.md` on 2026-12-26.

## Shipped

- New API `NaruSessionIntegrityReport` + `NaruSessionIntegrity`:
  - `verify(store, uuid, scope)` checks session metadata, task skeletons,
    history id/message count consistency, duplicate/blank history ids, and
    dangling history ids via all message pages; reports structured issues.
  - `repair(store, uuid, scope)` re-saves affected tasks with their resolvable
    messages (`saveHistory`), dropping only dangling/duplicate references and
    preserving valid messages, then re-verifies.
- `NaruSessionStoreManagerImpl.sessionStore()` now exposes the shared store
  handle instead of falling through to the unsupported default.
- `/session verify [--repair] [--id=<prefix>|--name=<name>]` prints clean
  summary or structured issues, can repair dangling references, and returns an
  error status when issues remain.

## Tests

- New `NaruSessionIntegrityTest` (store-file module): clean verify, deleted
  history file detection, repair preserving valid messages, and missing
  metadata detection.
- `NaruSessionDirectiveTest.verifyReportsCleanSavedSession` covers the
  `/session verify` / `--repair` directive path.
- Existing journal/checkpoint and session-store contract tests remain green.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl modules/naru-store-file -Dtest=NaruSessionIntegrityTest test` | **2 tests, green** |
| `mvn -o -B -ntp -pl modules/sessions/naru-sessions-impl -Dtest=NaruSessionDirectiveTest test` | **33 tests, green** |
