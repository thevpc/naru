# T2 Per-row `asOf` and stale-preset reporting — done

Moved out of `todo/todo-thinking-control.md` on 2026-12-25.

## The question the item asked

> The v2 table uses one `AS_OF` constant for every built-in. A stale row is invisible to the user.
> Surface `preset (as of YYYY-MM-DD)` in `/thinking` and `/model show`, and optionally warn when a
> matching row is older than a configurable threshold.

## Shipped

- `NaruThinkingPresets.Preset` already carries a per-row `asOf` (built-ins default to
  `AS_OF = 2026-12-06`; user files may override per row); `Match.asOf()` carries it out.
- `NaruThinkingSupport.Lookup` carries `asOf` alongside the capability/source/cached flag, with
  the old three-argument constructor kept for compatibility. Preset lookups pass `preset.asOf()`;
  `withPresetWire` keeps the date when it borrows a preset's wire.
- `NaruThinkingSupport.describeSource(Lookup)` renders `preset (as of 2026-12-06)` for dated
  sources.
- `NaruThinkingSupport.PRESET_MAX_AGE_DAYS_KEY` (`model.thinking.presetMaxAgeDays`, default 180)
  and `presetStaleWarning(task)`: reports `preset as of … is N days old (threshold M); verify it
  against the provider` when a preset lookup is older than the threshold; `0`/negative disables
  the warning; unparseable dates and non-preset sources stay silent.
- `/thinking` now prints the source beside the capability line and adds the stale warning when
  applicable.
- `/model show` was missing; added as a subcommand showing the current model, thinking capability
  and `preset (as of …)` source, plus the same stale warning. Its result element carries `model`,
  `thinkingCapability` and `thinkingSource`.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl core/naru-api -Dtest=NaruThinkingPresetsTest test` | **7 tests, all green** |
| `mvn -o -B -ntp -pl modules/llm/naru-llm-impl,core/naru-api test` | **335 tests, 0 failures, 0 errors** |
| `mvn -o -B -ntp -pl test/naru-agent-test -Dtest=NaruThinkingSettingsTest test` | **22 tests, all green** |
| `mvn -o -B -ntp install` (full reactor, offline) | **BUILD SUCCESS** |
