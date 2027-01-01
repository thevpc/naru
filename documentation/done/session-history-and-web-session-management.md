# Durable session history API, web history/delete, and ACP session/load — done

Completed on 2027-01-01. This batch makes persisted conversations readable without
activating a live session and closes the main reconnect gap in the built-in web and ACP
clients.

## Durable history API

- New `NaruSessionHistory` in `naru-api`:
  - `read(workspace, sessionId)` returns per-task `TaskMessages(taskId, taskName, messages)`
    from the live session when running or from the workspace's shared session store when
    hibernated/stopped, without creating or starting a session.
  - `replay(workspace, sessionId)` flattens the tasks through `NaruTranscriptReplay` so hosts
    get the same text/thinking/tool-card classification as live turns.
- `NaruResourceInfo` exposes `getVisibility()` alongside the existing `getMode()`.

## HTTP server session management

- `GET /sessions` now includes saved metadata where available: `name`, `createdAt`,
  `updatedAt`, `visibility`, plus `live`.
- `GET /sessions/{id}/history?limit=200` (max 1000) returns replay items:
  - text items with `kind`, `mode`, `role`, `text`, `taskId`, `taskName`;
  - tool items with `kind`, `toolName`, `toolCallId`, `status`, `arguments`, `result`,
    `durationMillis`;
  - `count` and `truncated` indicate whether older items were dropped from the tail.
- `DELETE /sessions/{id}` deletes a saved/idle session. Active turns return 409 until
  cancelled; an idle live session is saved and stopped first, then removed from the
  catalog and `knownSessions`.
- CORS preflight now advertises `DELETE` as allowed.

## Built-in web client

- Reconnecting or selecting a session loads `/sessions/{id}/history` and renders user
  messages, agent answers, thinking blocks and tool cards instead of leaving a blank log.
- Adds a Delete button that calls `DELETE /sessions/{id}` and resets the local session.
- Keeps streaming replies, image attachments, pending-input answers, approvals and turn
  cancellation from the previous batch.

## ACP reconnect

- `initialize` now advertises `agentCapabilities.loadSession: true`.
- New `session/load` accepts `sessionId` and `cwd`, verifies the saved (or live) session,
  registers it, and replays durable history as ACP `session/update` notifications
  (`user_message_chunk`, `agent_thought_chunk`, `agent_message_chunk`, `tool_call`) before
  responding with `{sessionId}`. Subsequent `session/prompt` calls continue the same
  durable conversation.

## Tests

- `NaruAdaptersTest`:
  - `httpHistoryAndDeleteExposeSavedConversation` covers turn → history from both the live
    and a fresh workspace store → DELETE → 404 afterwards.
  - `acpSessionLoadReplaysPersistedHistory` runs a prompt in one ACP adapter, starts a
    second adapter over a fresh workspace, calls `session/load`, and asserts the replayed
    user and agent chunks.
  - web page assertions cover history and delete controls.
- Existing `LibraryWebParityTest`, cancellation, shell-job, parity, tag-lint and plan-mode
  tests remain green.
- `InputPaneLayoutTest` now waits for EDT layout geometry to settle instead of sampling
  immediately after one flush, removing a loaded-CI timing flake in the desktop suite.

## Verification

- Targeted tests: `NaruAdaptersTest` (9), `LibraryWebParityTest` (3), plus the previous
  cancellation/shell/parity suites.
- Full reactor: `DISPLAY=:1 mvn -o -B -ntp install` → **BUILD SUCCESS**.
- Desktop turn-host suite: `-Dnaru.desktop.host=turn test` → **439 tests, 0 failures**.
