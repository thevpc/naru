# T4 Expose thinking tokens to usage listeners — done

Moved out of `todo/todo-thinking-control.md` on 2026-12-25.

## The question the item asked

> `NaruResponse` now carries `thinkingTokens` on batch and streaming paths, but
> `NaruSessionUsageListener.onModelCall` only receives prompt / completion / cache counts, so the
> budget extension cannot price reasoning separately. Keep the normalization contract and update
> the task call path and shipping listeners so reported thinking reaches listeners as its count and
> unreported stays `-1`.

## Shipped

- `NaruSessionUsageListener` gained a default overload:
  `onModelCall(..., cacheReadTokens, long thinkingTokens, labels, duration)`.
  Existing listeners that implement only the old eight-argument method keep compiling and receive
  the same callbacks through the default delegation. `thinkingTokens` is documented as a subset
  of `completionTokens`, never an addition, and `-1` means unreported.
- `NaruSession` gained the matching default `reportModelCallUsage(..., thinkingTokens, ...)`
  overload; `NaruSessionImpl` dispatches it to listeners and its old eight-argument method
  delegates with `-1`, preserving existing callers.
- `NaruTaskImpl` now passes `r.getThinkingTokens()` into the session usage seam, and
  `NaruTitleExtension` passes `response.getThinkingTokens()` for titling calls.
- Added `NaruScriptedModelProvider.whenResponse(...)` so tests can script full response metadata.
- Tests in `NaruSessionUsageReportingTest`:
  - new callback receives `30` and unreported `-1` while an old listener still receives the old
    counts unchanged;
  - end-to-end through `NaruTaskImpl` and a scripted provider, a response with `thinkingTokens=30`
    arrives as `30` and a response without it arrives as `-1`.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl core/naru-api,core/naru-impl -Dtest=NaruSessionUsageReportingTest,NaruScriptedModelProviderTest test` | **13 tests, all green** |
| `mvn -o -B -ntp install` (full reactor, offline) | **BUILD SUCCESS** |
