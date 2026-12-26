# TurnApiHost adapter — done

Completed on 2026-12-26. Adds the `NaruSessionHandle`-backed desktop host adapter on the same
`TranscriptEvent` output seam as `InteractionHost`.

## What landed

- New `TurnApiHost extends InteractionHost` in `app/naru-desktop/.../host/`:
  - `build(NaruSessionBuilder)` configures the builder with itself as `interaction`, turn-event
    `listener`, and `sessionListener`, then stores the built `NaruSessionHandle`.
  - `attach(NaruSessionHandle)` supports wrapping a pre-built handle.
  - `submit(...)` delegates to the handle's `submit(NaruInput)`.
  - Raw output, streaming fragments and tool-call reports arrive through the inherited
    `InteractionHost` interaction delegate, preserving modes and task ids without duplicating
    them from turn events.
  - Turn events add what a raw interaction callback cannot: `INPUT_REQUESTED` becomes a normal
    `TranscriptEvent.InputRequested` with a `NaruInputRequest` that submits the answer back to
    the handle using the same request id; `ERROR` is rendered as an error chunk; `HIBERNATING`
    closes the open block; `HIBERNATED` leaves the host usable for the next submit.
  - Answering an input request goes through the handle (`NaruInput` with `requestId` and
    optional idempotency key), preserving handle FIFO/interrupt/idempotency behavior. Cancelling
    cancels the parked live task when the backend session is available.
  - `sessionStarted`/`onSessionReloaded`/`sessionStopped` track the live session only for task
    lookup when an input request needs `task()`.

## Session-model integration

- `NaruSessionHandle` gained default `openSession()` and `NaruSessionHandleImpl` implements eager
  activation: it creates/starts the live session under the same per-session lock, registers it in
  the live table, and returns the `NaruSession`. Handles that only need turn submission can keep
  using the default unsupported implementation.
- `TurnApiHost` now:
  - delegates `open`, `onResume`, and `sessionStarted`/`onSessionReloaded` so its live session is
    visible to the model;
  - accepts a `NaruSessionListener` delegate and forwards all session/task/message/rename/tag
    callbacks to it, so the existing desktop model listener works unchanged over a handle;
  - exposes `openSession()` for eager model boot.
- `NaruSessionModel` detects a `TurnApiHost` constructor host:
  - builds the handle with `TurnApiHost.build(builder)`, installs the model listener as the host's
    session-listener delegate, opens the session eagerly, and skips the direct `session.start()`;
  - keeps all existing model/transcript/permission/version/event-log bindings on that live session;
  - routes plain chat submissions through `TurnApiHost.submit(...)` after the pending-input path,
    while directives continue to run through the task's directive path and flow back over the
    shared interaction/transcript seam.

## Tests

`TurnApiHostTest` (3 tests) covers builder configuration/handle identity, delegated output and
tool-call events, input-request publication and single-answer forwarding with request ids, error
rendering, hibernate block closure without a false host-close, and direct submit delegation.
`TurnApiHostModelTest` boots the real `NaruSessionModel` over `TurnApiHost`, confirms the live
handle session and interactive task are exposed before the first turn, and runs a `/print`
directive whose output reaches the transcript through the shared host seam.

| Command | Result |
| --- | --- |
| `DISPLAY=:3 mvn -o -B -ntp -pl app/naru-desktop -am -Dtest=TurnApiHostTest,TurnApiHostModelTest -Dsurefire.failIfNoSpecifiedTests=false test` | **4 tests, green** |
| `mvn -o -B -ntp -pl core/naru-api,core/naru-impl -Dtest=NaruSessionHandleTurnTest -Dsurefire.failIfNoSpecifiedTests=false test` | **10 tests, green** |
| `DISPLAY=:3 mvn -o -B -ntp install` | **BUILD SUCCESS** (full reactor; run after the TurnApiHost/model integration changes) |

## Full widget-suite host parameterization

- Added `TestHosts.newHost()` and the `-Dnaru.desktop.host=turn` selector; every widget/model test
  that bootstraps a session or builds a `NaruSessionModel` now uses the shared selector (except
  tests that explicitly exercise `InteractionHost` internals or `TurnApiHost` itself).
- `MainWindow` uses the same property through `newSessionHost()` for both fresh session creation
  and cached-session reopen, so window-level tests such as `SessionSwitchCacheTest` run over
  either host.
- `TaskMonitorTest` asserts the selector actually produced `TurnApiHost` in turn mode, preventing
  a false-green run if the property were not propagated to the test JVM.

### Full-suite runs

| Command | Result |
| --- | --- |
| `DISPLAY=:3 mvn -o -B -ntp -Dnaru.desktop.host=turn install` | **BUILD SUCCESS** — full reactor with the widget suite running over `TurnApiHost` |
| `DISPLAY=:3 mvn -o -B -ntp install` | **BUILD SUCCESS** — full reactor with the default `InteractionHost` |

Phase 6's acceptance criterion is now met: the same widget/model suite passes against both
hosts through the shared `TranscriptEvent` seam, with directives, input requests, tool calls,
errors, hibernate boundaries and eager session boot covered.
