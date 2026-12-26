# Session versions: live commit/restore and desktop History panel — done

Completed on 2026-12-26. Closes the Phase 3 **versions/diff panel** gap: the version store API
already existed, but no live path could snapshot current state or restore a committed version,
and the desktop had no history UI.

## Engine

- `NaruSessionVersionStore` gained two default convenience methods, preserving compatibility
  for every raw store implementation:
  - `commit(String reason, String label)` — snapshots the live session bound to this handle
    and commits it. The bound handle returned by `NaruSession.versionStore()` implements it;
    a raw store handle explains that it is not bound instead of guessing.
  - `restore(String seqOrLabel)` — restores a committed version into the live session,
    persists the restored state as current session state, and returns a `NaruRestoreResult`
    with task/message counts and any partial problems.
- `NaruSessionImpl` implements both under the stop-the-world lock, with original runtime
  exceptions unwrapped so callers see the documented `IllegalStateException` for an unsaved
  session and `IllegalArgumentException` for an unknown version.
  - Commit captures session metadata, task skeletons and complete histories (loading
    persisted history for tasks that are not currently hydrated), routines, and extension
    save state. Persistence-only `NaruSessionData.version` is normalized out of the snapshot
    so identical state hashes to the same version.
  - Restore rebuilds tasks/routines/extensions, writes the result back through the live store
    without emitting duplicate message-complete callbacks, reloads the scheduler, and fires
    the normal session-reloaded listeners so hosts rebuild their views. HEAD is not moved:
    committed history stays immutable.
- `NaruFileSessionVersionStore.commit` now honours the store contract already implemented by
  the JDBC store: committing an identical manifest returns the existing version instead of
  appending a duplicate, and an already-used label is rejected before writing.
- No scheduler, model, task semantics, or terminal-REPL path changed.

## Desktop

- `VersionsModel` is the EDT-confined projection of the bound session's version list/HEAD.
  Its blocking commit/label/restore/diff/gc actions call the bound engine handle; the pane
  refreshes the model on the EDT when the worker finishes.
- `VersionPane` is the new **History** rail tab:
  - newest-first version list with HEAD/label/reason/time, metadata detail, and a **Compare
    to** selector;
  - asynchronous task-level diff against the selected version, defaulting to HEAD (or the
    previous version when HEAD is selected), with generation guarding against stale results;
  - **Commit…**, **Label…**, **Restore**, and **Clean…** actions with dialogs/confirmations,
    busy-state button gating, and an honest status line;
  - selected-version preservation across refreshes and `selectVersion(seq)` /
    `selectedVersionSequence()` for gate harnesses.
- `VersionText` owns all row/detail/diff/outcome wording for headless tests.
- `NaruSessionModel` binds `versions` after boot and detaches it on shutdown.
- `MainWindow` caches the pane per session view, disposes it with the view, adds the glyph
  and tooltip, and exposes `showVersion(seq)` / `selectedVersionSequence()`.
- `TabGlyphs.Kind.HISTORY` adds the clock face glyph; its distinctness from the other four
  tabs is covered by the existing painted-pixel test.

## Console parity

`/session` now exposes the same version handles the desktop History panel uses:

- `/session commit [<reason>...] [--label=<label>]` saves and commits the running session.
- `/session versions` lists committed versions newest first with `HEAD`, label and reason.
- `/session label <version> <label>...` labels a committed version.
- `/session diff <from> <to>` prints task-level added/removed/changed lines.
- `/session restore <version>` restores a committed version into the running session;
  `/session restore` with no version keeps its existing reload-from-store meaning.
- `--id`/`--name` selectors work with all five subcommands and complete through the same
  live-plus-saved session catalog as the other `/session` commands.

## Tests

| Command | Result |
| --- | --- |
| `mvn -o -B -ntp -pl core/naru-api,core/naru-impl,modules/naru-store-file -Dtest=NaruSessionVersioningTest,NaruSessionInputApiTest -Dsurefire.failIfNoSpecifiedTests=false test` | **8 tests, green** (new 2 in `NaruSessionVersioningTest`) |
| `DISPLAY=:3 mvn -o -B -ntp -pl app/naru-desktop -am -Dtest=VersionsModelTest,VersionTextTest,VersionPaneTest,TabGlyphsTest -Dsurefire.failIfNoSpecifiedTests=false test` | **9 tests, green** (`VersionsModelTest` 1, `VersionTextTest` 2, `VersionPaneTest` 1, `TabGlyphsTest` 5) |
| `mvn -o -B -ntp -pl modules/sessions/naru-sessions-impl -Dtest=NaruSessionDirectiveTest test` | **34 tests, green** (includes commit/versions/label/diff/restore CLI coverage) |
| `DISPLAY=:3 mvn -o -B -ntp install` | **BUILD SUCCESS** (full reactor; run after the versioning/console changes) |

Coverage includes auto-saving before commit for a fresh session, commit/diff/label/restore
through both the engine handle and the desktop model, unchanged-state dedupe, duplicate-label
protection, unsaved/unknown-version errors, current-store persistence across a fresh
activation, HEAD staying fixed after restore, the History pane's newest-first selection,
default compare targets, async diff rendering, commit/label/restore/gc actions, and glyph
distinctness.
