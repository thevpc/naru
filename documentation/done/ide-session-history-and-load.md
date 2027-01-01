# IDE adapter persisted sessions, load and history — done

Completed on 2027-01-01.

- `NaruIdeAdapter.initialize` advertises `history`, `load` and `savedSessions`.
- `session/list` now merges saved workspace-catalog sessions with in-memory adapter
  sessions (`sessionId`, `name`, `cwd`, `saved`, `live`).
- `session/load` verifies a live or saved session ID and registers a cwd for it.
- `session/history` returns canonical replay items (text or tool cards with task id,
  mode, role/text or tool status/arguments/result) via `NaruSessionHistory`.
- `NaruAdaptersTest` covers chat in one IDE adapter, reopening in a fresh workspace
  adapter, load/list/history, and preserved transcript content.
