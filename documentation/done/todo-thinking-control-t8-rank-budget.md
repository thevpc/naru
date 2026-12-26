# T8 Configurable rank-to-budget table — done

Moved out of `todo/todo-thinking-control.md` on 2026-12-25.

## The question the item asked

> Ranks map to budgets through `NaruThinkingTuning` (key `model.thinking.levelBudgets`,
> defaults 1k/4k/8k/16k/32k), clamped to the model range. Document the key, make overrides
> actually reach resolution, show the effective budget in `/thinking`, and warn on invalid
> tables.

## Shipped

- Kept `model.thinking.levelBudgets` as the single canonical key (documented in
  `thinking-control-mapping.md`; no second `rankBudgets` key) and made its warnings observable
  through `NaruThinkingTuning.warnings()`.
- `NaruThinkingTuning.parse` now records malformed entries (`broken`, `low:-5`, `medium:abc`,
  `max:`) as warnings while valid entries still apply and defaults remain the fallback.
- Wired `NaruThinkingTuning.from(task)` into `NaruThinkingSupport` resolution, setting,
  model-switch resolution/probe so task/session config overrides actually reach the resolver,
  and carried tuning warnings into the resolution warnings shown by `/thinking`.
- `/thinking` prints `budget : N tokens (rank <rank> via model.thinking.levelBudgets)` when a
  rank resolves on a budget model (the effective request already shows the numeric budget).
- Fixed a resolver bug found by the budget+toggle test: a capability with both a toggle and a
  depth axis no longer emits the "only supports on/off; the requested depth becomes 'on'" warning.
- Added `NaruThinkingTuningTest` (override, clamping still COERCED, invalid entries warn and
  fallback, blank input silent, toggle+budget no false warning) and an agent-level
  `NaruThinkingSettingsTest` covering config override, `/thinking` budget line, invalid table
  warning and clamped COERCED result.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl core/naru-api -Dtest=NaruThinkingTuningTest,NaruThinkingResolverTest,NaruThinkingCapabilityTest test` | **20 tests, all green** |
| `mvn -o -B -ntp -pl test/naru-agent-test -Dtest=NaruThinkingSettingsTest test` | **23 tests, all green** |
| `mvn -o -B -ntp -pl core/naru-api,modules/llm/naru-llm-impl,test/naru-agent-test test` | **446 tests, 0 failures, 0 errors** |
| `mvn -o -B -ntp install` (full reactor, offline) | **BUILD SUCCESS** |
