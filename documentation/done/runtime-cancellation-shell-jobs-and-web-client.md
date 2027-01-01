# Runtime cancellation, background shell jobs, and upgraded web client — done

Completed on 2027-01-01. This batch closes practical long-running-work gaps across the
library, HTTP/web, ACP and IDE surfaces without changing the public tool/permission model.

## True turn cancellation

- `NaruTurn` gained a default `cancel()` method (source/binary compatible for custom turn
  implementations). `NaruSessionHandleImpl` implements it by marking the turn interrupted,
  cancelling active session tasks and waking the turn driver; unfinished turns complete as
  `NaruTurnStatus.INTERRUPTED` without waiting for a blocked model call to return.
- Fixed the interrupted-completion path so it no longer starts a stop-the-world save while
  a cancelled worker is still unwinding its tick (the save could wait indefinitely on the
  worker).
- **HTTP/web**: `POST /sessions/{id}/cancel` cancels all active turns for a session and
  returns `{session, cancelled, cancelledTurns}`. The server tracks active turns from
  submission through SSE or JSON completion.
- **ACP**: `session/cancel` now calls the real turn cancellation instead of only detaching
  the event subscriber, and the prompt responds with `stopReason: cancelled`.
- **IDE adapter**: chat/prompt now runs on a worker thread, advertises `cancel: true`,
  accepts `session/cancel` notifications or requests, adds `session/list`, and returns
  `status: INTERRUPTED` when a chat is cancelled. Same-session concurrent chats are
  rejected as busy.
- **Blocking shell**: `run_shell` now polls task kill/interrupt flags, terminates its whole
  process tree on cancellation, and reports `shell tool command cancelled` promptly instead
  of waiting for its timeout.

## Background shell jobs

- `shell_start`, `shell_output`, `shell_status`, and `shell_kill` are registered in the
  `sh` toolset with the session-scoped `shell-jobs` extension.
  - `shell_start` applies the same shell EXECUTE permission check as `run_shell`, starts
    `/bin/sh -c`, closes stdin, and redirects merged stdout/stderr to a temporary log.
  - `shell_output` reads a bounded tail (default 8,000, max 51,200 chars), with optional
    `wait_seconds`.
  - `shell_status` lists session jobs or reports one job's pid/status/exit code/command/
    working directory/timestamps/output size.
  - `shell_kill` kills the job and its descendants (polite then forced) and reports the
    resulting status.
- Jobs are isolated per session; when the session stops, `ShellSessionExtension` kills
  running jobs and deletes their temporary logs. A JVM shutdown hook covers library use.
- `ShellProcesses` centralizes bounded process-tree termination for both blocking and
  background shell tools.

## Built-in web client upgrades

`NaruWebAdapter` page now:
- streams replies live through the SSE `/turns?stream=true` and `/inputs?stream=true`
  events (with JSON fallback when the server does not return an event stream);
- supports attaching up to 4 images (10 MiB each), sending base64 image arrays with turns
  or pending-input answers;
- loads session ids from `/sessions` and offers a New Session button;
- lists pending input questions from `/sessions/{id}/inputs`, lets the user choose among
  multiple questions, and answers the selected request;
- offers a Cancel button wired to `/sessions/{id}/cancel`;
- keeps the existing approvals list/Approve/Always/Deny controls and bearer-token flow.

The embedded JavaScript was syntax-checked with Node (`node --check`).

## Tests

- `NaruSessionHandleTurnTest`: added `cancelRequestsInterruptionAndReportsInterrupted`.
- `NaruAdaptersTest`: added HTTP cancel, ACP cancel and IDE cancel tests; Web page assertions
  cover SSE, image attachments, pending inputs and cancel.
- `ShellJobsTest`: start/wait/output/status/list, running-job kill and process-tree cleanup,
  permission denial, session-extension cleanup, and `run_shell` task interruption.
- `LibraryWebParityTest`, `NaruPlanModeToolGateTest`, `NaruTagRegistryLintTest`,
  `NaruToolParityRegressionTest` remain green (new shell tools wear `exec` and stay out of
  plan mode).

## Verification

- Targeted tests: `NaruSessionHandleTurnTest` (11), `ShellJobsTest` (5),
  `NaruShellGuardTest` (3), `NaruAdaptersTest` (7), `LibraryWebParityTest` (3),
  parity/tag/plan tests (14).
- Full reactor: `DISPLAY=:1 mvn -o -B -ntp install` → **BUILD SUCCESS**.
- Desktop turn-host suite: `-Dnaru.desktop.host=turn test` → **439 tests, 0 failures**.
