# Finish turn concurrency semantics — done

Completed on 2026-12-26 (README required item).

## Shipped

- **Idempotent retries persist original outcomes.** `NaruSessionData`/`NaruSessionImpl`
  persist a map of input idempotency key → original `NaruTurnResult` (status, pending
  inputs, lagged flag and failure description) in session metadata. Re-submitting the same
  key on the same handle, a fresh handle, or after hibernation/reload returns the exact
  original outcome without calling the model or appending history. An in-flight duplicate
  key links to the active turn's future instead of running twice; legacy delivered-key
  sessions without an outcome keep the old fallback.
- **Queued input is sequential and routed per turn.** Each submission remembers its own
  interaction/listener. The driver delivers one queued input when the parked task is ready,
  activates output/events for that turn only, completes the settled current turn
  (`AWAITING_INPUT`) before starting the next queued one, and keeps FIFO order. A queued
  turn's output never overwrites the previous turn's interaction.
- **`INTERRUPT` implemented.** Submitting while busy under `NaruBusyPolicy.INTERRUPT`
  cancels the running tasks, marks the active turn interrupted, wakes the driver, refuses
  the new turn with `NaruSessionBusyException`, and the interrupted turn completes with
  `NaruTurnStatus.INTERRUPTED` (no failure).
- **Disconnect behavior defined.** `NaruTurn.disconnect()` detaches the event subscriber
  (stops further callbacks and clears queued events) while the turn continues and persists
  normally; the future still resolves and history survives.
- Event emission in `TurnEvents` is synchronized so listener-visible `seq` order is strictly
  increasing across producer threads. Event queue overflow still marks `lagged` and drops
  events rather than blocking the turn.

## Tests

`NaruSessionHandleTurnTest` (10): existing hibernate/wake, save-wait, pooled/eviction tests
plus idempotent replay, queued turns with per-turn output, `INTERRUPT`, and disconnect.
`NaruBackendAcceptanceTest` (6): concurrent queued submits, event sequence ordering, and
other acceptance coverage.

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl core/naru-impl -Dtest=NaruSessionHandleTurnTest test` | **10 tests, green** |
| `mvn -o -B -ntp -pl core/naru-impl -Dtest=NaruBackendAcceptanceTest test` | **6 tests, green** |
