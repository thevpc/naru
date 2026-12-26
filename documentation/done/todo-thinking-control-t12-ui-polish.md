# T12 UI polish deferred from v2 — done

Moved out of `todo/todo-thinking-control.md` on 2026-12-25.

## The question the item asked

> Native-value dropdown currently reuses one list; give effort and mode their own groups so
> `native:mode=` vs `native:` is obvious. Show `approximate`/`coerced` per axis beside the
> control, not only in the tooltip. Remember the last budget/native entered per model, so switching
> models does not lose the typed value. Add a "source" chip (`task`/`session`/`model default`/
> `none`) next to the label.

## Shipped

- `ThinkingControl` now:
  - groups native choices under `-- thinking modes --` and `-- effort / depth levels --` headers,
    with a bold muted renderer; group headers are ignored by the selection listener rather than
    being stored as values;
  - marks `COERCED` stops as `base (coerced)` in the stop dropdown as well as `approximate` and
    `ignored`;
  - shows a per-axis exactness label beside the control (`thinking: approximate · depth:
    coerced`, omitting exact axes) instead of leaving it only in the tooltip;
  - remembers typed budget text and selected native values per `provider/model` and restores
    them on model switch, without applying them (only an explicit action calls
    `task.thinking(...)`, so no-op sets still publish nothing);
  - shows a muted source chip next to `Thinking` with `task`, `session`, `model default`, `none`
    (or another precedence source), plus an accessible name/tooltip.
- Added `ThinkingControlPolishTest` covering grouped native items and ignored group headers,
  per-axis exactness display, per-model budget/native memory without implicit apply, and the
  source chip across `model default` → `task` → `session`.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl app/naru-desktop -Dtest=ThinkingControlPolishTest,ThinkingControlPolicyTest test` | **5 tests, all green** |
| `mvn -o -B -ntp install` (full reactor, offline) | **BUILD SUCCESS** |
