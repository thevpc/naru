# N2 Budget caps and alerts — done

Moved out of `todo/todo-next-features.md` on 2026-12-26.

## Shipped

- `NaruBudgetCap` + `NaruBudgetCapStatus`: persisted token cap with id,
  `maxTokens`, `warnPercent`, and optional label selectors (project/session/task
  or arbitrary `k=v`), plus used/remaining/warning/exceeded status.
- `NaruBudgetAgentExtension` now persists caps in
  `.naru/config/budget-caps.tson` (same project-level pattern as prices),
  merging on load and saving on set/unset.
- `NaruBudgetService` exposes `caps()`, `setCap`, `unsetCap`, and
  `capStatuses(task)`. Usage sums prompt+completion tokens over transactions
  matching the cap's label query and only evaluates caps applicable to the
  current task/session/model labels.
- Added `NaruSessionExtension.refuseModelRequest(task)` pre-flight hook; called
  in `NaruTaskImpl.chat()` before any transport. `NaruBudgetExtension` returns a
  clear refusal when a matching cap is reached (`budget cap '<id>' exceeded: used
  / limit tokens`).
- `NaruBudgetExtension.onModelCall` emits a deduplicated `budget-cap-alert`
  session event and task history warning at the configured warning threshold
  and once when exceeded.
- `/budget cap list|set <id> --max-tokens=N [--warn-percent=N]
  [--scope=project|session|task] [--label k=v]|unset <id>` added; accounting
  writes stay protected by the existing `budget` update permission gate.
- `/budget` report prints active cap status (`used / limit`, remaining, ok/
  warning/EXCEEDED).

## Tests

`NaruBudgetCapsTest` (4 tests):
- caps persist across sessions in the project file and unset removes them;
- threshold warning event/history then hard refusal at limit, with no duplicate
  exceeded alert;
- session-scoped cap ignores usage and calls in another session;
- `/budget cap set|list|unset` directive path.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl modules/budget/naru-budget-impl -Dtest=NaruBudgetCapsTest test` | **4 tests, green** |
