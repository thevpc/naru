# N5 Model capability catalog and fallback routing — done

Moved out of `todo/todo-next-features.md` on 2026-12-26.

## Shipped

- New `NaruModelRouter` API:
  - reads ordered fallback keys from `model.fallbacks` (comma/newline string or
    array), keeps the primary first, deduplicates, parses `provider/model` keys;
  - `isRetryable(Throwable)` classifies provider/network/timeout/429/503 failures
    as retryable while refusing permission, budget, history and cancellation
    errors;
  - new `NaruModelRetryableException` for explicit retryable provider failures.
- `NaruTaskImpl.chat()` now tries the ordered candidate chain: a retryable
  failure logs a warning and falls back, a successful fallback records which
  model answered, exhausted chains rethrow the last failure, and non-retryable
  failures never try another model. Model-call listener now reports the actual
  candidate key.
- New `NaruModelCapabilityCatalog` snapshot API (`Entry` with provider/model,
  context, tools/vision/thinking/streaming/free/local, capability keys), cached
  per session with `--refresh`/invalidate support.
- `/model catalog [--refresh]` prints catalog facts; `/model route [<model>]`
  prints the resolved primary/fallback chain.

## Tests

`NaruModelFallbackTest` (4 tests):
- retryable failure falls back and records both fallback warning/answer model;
- non-retryable failure does not call fallback;
- exhausted chain reports last retryable error after two calls;
- catalog snapshot carries capability facts and route candidates parse arrays.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl core/naru-impl -Dtest=NaruModelFallbackTest test` | **4 tests, green** |
