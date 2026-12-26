# Residual backlog cleanup — done

Completed on 2026-12-26 after the main store/turn/lifecycle backlog.

## Implemented

- **Budget per-routine attribution.** Calls made while a `call`ed routine is
  active now carry the built-in `routine` label from the top task frame. Built-in
  labels win over user labels in both transaction stamping and cap applicability.
  `NaruRoutineMem.appendLine` no longer throws on an empty routine.
- **Pair-aware `/history delete`.** Selection is mapped from the displayed context
  view back to raw history by identity; tool-call groups (assistant calls plus every
  result by call id) expand to a fixed point so dropping a call or result removes
  the whole exchange. `/history delete` also no longer indexes engine/covered lines
  by display row.
- **Web search JSON parsing.** `WebToolHelper` now parses DuckDuckGo responses with
  `NElementReader.ofJson()` instead of string slicing (escaped strings, nested
  `Topics`, malformed input degradation); `WebSearchBuilder` reuses the same code.
- **Non-blocking task `/sleep`.** Inside a scheduler tick, `NaruTask.sleep` parks the
  task (`BLOCKED_ON_EVENT`) and schedules a timed wake on a lazily created daemon
  scheduler owned by the session scheduler, so one sleeping task neither blocks the
  worker nor blocks stop-the-world save/hibernate. Direct calls outside a tick keep
  synchronous behaviour with cancellation/interrupt restoration. Scheduler shutdown
  cancels timers.
- **Permission model gate and readline identity.** Model calls check
  `model <provider>/<model>` with `call` before protocol/transport (DENY throws
  `NaruAccessDeniedException`; ASK consumes allowance or requests a ticket).
  Readline statements and statements parsed from prompt input are stamped with the
  session user actor.
- **Permissions M7 hardening.** The permissions extension is a policy listener:
  non-allowed decisions append a bounded denial audit and fire `perm.denied`;
  `perm.policy-loaded` fires after project-rule load/reload; `/permission doctor`
  reports coverage, config/builtins, project file presence, unconfigured domains and
  recent denials.
- **Native Gemini `CachedContent` lifecycle.** `EXPLICIT_RESOURCE` now creates a
  real cached resource (`POST /v1beta/cachedContents`), sends only the volatile
  suffix with `cachedContent`, reuses an unchanged usable resource, deletes and
  recreates on growth/divergence/expiry, and falls back to a full uncached request
  on create failure. Baseline keys are scoped to the resource prefix.
- **Docs.** Updated budget, permissions, prompt-caching verification notes; added
  user guides for budget and permissions/approvals and listed routines guide.

## Tests added / run

- `NaruBudgetExtensionTest` (+ routine attribution/cap)
- `NaruHistoryDropTest` (pair-aware deletion, display/raw index mapping)
- `WebSearchResponseTest` (escaped JSON, nested topics, malformed degradation)
- `NaruSleepDirectiveTest` (non-blocking worker yield, timed resume)
- `NaruAccessEnforcementTest` (model gate), `NaruActorThreadingTest` (readline identity)
- `NaruPermissionsEventsTest` (audit event), `NaruPermissionsDirectiveTest` (doctor)
- `NaruGeminiCachedContentHttpTest` (create/reuse/replace/expiry/fallback) plus
  existing Gemini/cache suites

Final full-reactor verification is recorded in the final build log after all edits.
