# Finish resource lifecycle behavior — done

Completed on 2026-12-26 (README required item).

## Shipped

- Added `NaruRegistry.resumeToolsets()` / `NaruRegistryImpl.resumeToolsets()`: after a
  resumed activation, pinned toolsets reopen, while `RESTARTABLE` toolsets are skipped so
  a remote MCP resource is not reconnected merely because a session woke up.
- Tool lookup (`registry.tools()` / `findTool()`) lazily opens unopened restartable
  toolsets on first use; `NaruSessionImpl.start()` calls `onResume` hooks for tools of
  pinned toolsets without forcing a tool catalog lookup that would wake lazy MCP servers.
- `isHibernateEligible()` still rejects hibernation when a `PINS` toolset or tool reports
  a live resource; `RESTARTABLE` toolsets do not pin the activation. On hibernate the
  restartable MCP transport is closed and reacquired on the next activation's first lookup.
- `NaruSessionImpl.start()` now calls `resumeToolsets()` on resumed activations and
  `openToolsets()` on fresh activations.

## Tests

`NaruBackendAcceptanceTest`:
- pinned live resource blocks `isHibernateEligible()` until released;
- restartable live resource does not pin;
- after close, `resumeToolsets()` reopens pinned toolsets only and first `registry.tools()`
  lazily reopens restartable ones.

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl core/naru-impl -Dtest=NaruBackendAcceptanceTest test` | **6 tests, green** |
