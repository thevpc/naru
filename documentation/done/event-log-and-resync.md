# Session event log listener, replay, and desktop event-log panel — done

Completed on 2026-12-26. Closes the remaining Phase 3 observability item **E4**:
an engine-safe listener/replay/gap contract on `NaruSessionEventLog`, and the desktop
`Events` inspector built over it.

## Engine contract

- `NaruSessionEventLog` now exposes default listener registration (`addListener` /
  `removeListener`), cursor replay (`replayAfter(long[, Predicate])`), and gap detection
  (`hasGapAfter(long)`). Defaults keep every existing implementation source- and
  behaviour-compatible.
- `NaruSessionEventLogImpl` stores listeners in a copy-on-write list and notifies them
  after appending the sequenced event. A failing observer is isolated and never fails
  an engine append; the existing internal session listener still runs first, so task
  history and log output are unchanged.
- `hasGapAfter` detects holes anywhere after the cursor, not merely an expired oldest
  event. Retention can drop a consumed/expired event while older events remain, so the
  implementation walks retained keys after the cursor and requires a contiguous run
  through `currentSeq()`.
- No scheduler, task, model, or terminal-REPL behaviour was changed.

## Desktop

- New `EventLogModel` is an EDT-confined, Swing-free projection of the session's
  `NaruSessionEventLog`. `NaruSessionModel` binds it after boot and detaches it on
  shutdown.
  - Attach replays retained events from sequence 0 into chronological rows.
  - Listener callbacks coalesce onto one EDT pull and read new events through
    `replayAfter(cursor)`.
  - A gap after the cursor, or a rewound/replaced log, automatically reloads all
    retained events, increments `resyncs`, and records `missingEvents`.
  - Explicit `resync()` does the same on demand.
  - Rows are capped at 2,000 (oldest evicted) with `trimmedEvents` tracked separately
    from engine retention loss.
- New `EventLogPane` is the **Events** tab inside **Inspect**. It shows newest first,
  supports filtering by sequence/name/task/payload, preserves a reader's selected event
  while newer events arrive, displays the complete payload and delivery counts, and has
  a **Resync** button with an honest footer (`no longer retained`, panel trimming, or
  resync count/cursor state). `EventLogText` owns row/detail formatting for headless
  tests.
- `InspectorPane` exposes the pane as `eventLogPane()` and disposes its listener with
  the rest of the inspector.

## Tests

| Command | Result |
| --- | --- |
| `mvn -o -B -ntp -pl core/naru-api,core/naru-impl -Dtest=NaruEventLogListenerTest -Dsurefire.failIfNoSpecifiedTests=false test` | **2 tests, green** |
| `mvn -o -B -ntp -pl app/naru-desktop -am -Dtest=EventLogModelTest,EventLogPaneTest -Dsurefire.failIfNoSpecifiedTests=false test` | **9 tests, green** (`EventLogModelTest` 6, `EventLogPaneTest` 3) |
| `DISPLAY=:3 mvn -o -B -ntp install` | **BUILD SUCCESS** (full reactor; run after the event-log changes) |

Coverage includes worker-thread append marshalling, initial replay, gap after cursor
with older events retained, explicit resync with missing sequence counting, gaps
already present on attach, detach cleanup, row cap/trimming, newest-first selection,
filter narrowing, selection preservation, resync footer status, and the inspector tab
wiring. Terminal regression is by construction: the engine change touches only the
event-log observation surface.
