# Thinking control — follow-ups

Companion to `../thinking-control-mapping.md` (the shipped v2 design, grammar,
preset matrix and verification date). Everything here was **deliberately
deferred** from the v2 implementation; the code is intentionally complete and
green without it. Each item has enough context, a plan sketch, acceptance
criteria and the files it will touch so it can be turned into a plan later.

Working rules for whoever picks an item up:

- Preserve the public contract: users/routines/config/persistence only ever see
  the portable setting (`default|off|auto|minimal..max|budget:<n>|native:...`).
  Capability stays adapter-internal.
- Keep exactly one resolution path (`NaruThinkingResolver`) and one capability
  lookup (`NaruThinkingSupport.lookup`/`capabilityFor`). Do not add a second
  lookup in a UI or directive.
- Keep the build green after each step, with the same commands used by v2:
  `mvn -q -Dmaven.test.skip=true install`, then the module tests, then
  `mvn -q -pl test/naru-agent-test test`.
- Provider facts must come with a source URL and a verification date in the
  mapping doc. If it cannot be verified, send nothing and mark it unverified.
- No compatibility shims unless the item explicitly says so.

---

## T1 Verify and finish the provider preset table

**Context.** The v2 preset table (`NaruThinkingPresets.builtIns()`) is
documentation-derived; no provider was contacted because no credentials were
available. Several rows are the most likely to drift first.

**Current rows that still need live verification**

| Provider | Row(s) | Open question |
|---|---|---|
| OpenAI | `gpt-6*`, `gpt-5.6*` | exact effort ladders (`minimal/none/xhigh/max`); whether `none` disables |
| OpenAI | `gpt-5*`, `o1*`, `o3*`, `o4*` | confirm `minimal`/`high` still accepted; sampling restrictions |
| Groq / Cerebras | `gpt-oss*`, `qwen/*` | per-model `none`/`default` spellings |
| Gemini native | `gemini-2.5*` | model-specific budget ranges; which models reject budget 0 |
| Gemini native | `gemini-3*`, `gemini-4*` | exact `thinkingLevel` vocabulary |
| Anthropic | `claude-sonnet-5-5*`, `claude-haiku-5*` | whether `{"type":"disabled"}` is accepted (`canDisable`) |
| Anthropic | `claude-opus-5-5*` | confirm `disabled` returns HTTP 400 at every effort |
| NVIDIA NIM | all rows | which hosted models honor `reasoning_effort` vs need `chat_template_kwargs` |
| llama.cpp | `*` | which templates accept `enable_thinking` / `reasoning_effort` |
| Ollama | `gpt-oss*`, `qwen3*` | `/api/show` `thinking` metadata shape and defaults |
| Qwen | `qwen3*`, `qwen-plus/max/turbo*` | whether any request-time budget exists |
| GitHub Models | `*` | service retired 2026-07-30; keep `NONE` unless it returns |

**Plan sketch**

1. Write a small, credential-safe probe harness (not committed with keys):
   read keys from env, call each endpoint once with a minimal reasoning prompt,
   record accepted/rejected fields and the returned usage shape.
2. Prefer additive rows over editing wildcard rows; keep generic wildcard rows
   first inside a provider because lookup scans from the end.
3. Update `documentation/thinking-control-mapping.md` with URL + date + result
   per row, and change `AS_OF` per row if the table is refactored to per-row
   dates (see T2).

**Acceptance**

- Every built-in row is either verified or explicitly marked `unverified` in
  the mapping doc, with the reason.
- A preset golden test exists per provider family for `default`, `off`, one
  rank, `budget:` and `native:` where meaningful.
- Unknown model names still fall through to `NEVER/NONE`.

**Files.** `core/naru-api/.../NaruThinkingPresets.java`,
`documentation/thinking-control-mapping.md`,
`modules/llm-models/.../test/NaruThinkingWireTest.java`.

---

## T2 Per-row `asOf` and stale-preset reporting

**Context.** The v2 table uses one `AS_OF` constant for every built-in. A stale
row is invisible to the user.

**Plan sketch**

1. Give `Preset` its own `asOf`; keep a single default date for rows written
   together.
2. Surface it in `/thinking` and `/model show` as `preset (as of YYYY-MM-DD)`.
3. Optionally warn in `/thinking` when the matching row is older than a
   configurable threshold (e.g. 180 days).

**Acceptance.** `/thinking` names the preset date; no behaviour change when the
date is current; a test asserts the date is carried into `Match`.

**Files.** `NaruThinkingPresets.java`, `NaruThinkingDirective.java`,
`NaruThinkingPresetsTest.java`.

---

## T3 Anthropic and Gemini streaming (plus streaming usage)

**Context.** Only OpenAI-compatible protocols and Ollama implement a streaming
parser in this codebase. Anthropic (`NaruModelProtocolAnthropicCompat`) and
Gemini native are batch-only. v2 therefore populates `thinkingTokens` from their
batch parsers, and from the OpenAI final usage frame on the streaming path
(`completion_tokens_details.reasoning_tokens`).

**Plan sketch**

1. Decide whether these protocols should stream at all before writing parsers;
   if yes, add `NaruAnthropicStreamParser` and `NaruGeminiNativeStreamParser`
   analogous to `NaruOpenAiStreamParser`.
2. Anthropic: read `message_delta.usage.output_tokens_details.thinking_tokens`
   where reported; otherwise leave `thinkingTokens` unset (-1), never 0.
3. Gemini: read `usageMetadata.thoughtsTokenCount` from the final chunk;
   `candidatesTokenCount` still excludes thoughts, so use the same
   normalization as the batch parser.
4. Do **not** change how thinking text is parsed, persisted or rendered.

**Acceptance.** Final-chunk fixtures per protocol; absent values stay `-1`;
batch results unchanged; `NaruStreamPipeline.thinkingTokens(...)` receives the
value exactly once.

**Files.** `ext/models/anthropic/`, `ext/models/gemini/`,
`NaruModelProtocolAnthropicCompat.java`, `NaruModelProtocolGeminiNative.java`,
`NaruThinkingWireTest.java` (or dedicated stream-parser tests).

---

## T4 Expose thinking tokens to usage listeners

**Context.** `NaruResponse` now carries `thinkingTokens` on batch and streaming
paths, but `NaruSessionUsageListener.onModelCall` only receives prompt /
completion / cache counts, so the budget extension cannot price reasoning
separately. v2 left the listener signature alone deliberately.

**Plan sketch**

1. Decide the shape: add a `long thinkingTokens` parameter (default `-1`) or a
   small `NaruModelCallUsage` record to avoid future signature churn.
2. Keep the normalization contract: `completionTokens` already includes
   reasoning tokens; the new field is a breakdown, not an addition.
3. Update `NaruTaskImpl` to pass `r.getThinkingTokens()` and the shipping
   listener implementations.

**Acceptance.** A scripted response with `thinkingTokens=30` reaches the
listener as `30`; a response without a report reaches it as `-1`; existing
listeners compile and behave the same when the value is unreported.

**Files.** `NaruSessionUsageListener.java`, `NaruSessionImpl` (usage dispatch),
`NaruTaskImpl.java`, `NaruResponse.java`, budget extension tests.

---

## T5 llama.cpp / local OpenAI-compatible capability probe

**Context.** The preset is a toggle with no probe. `chat_template_kwargs` is
template-dependent, and `--reasoning-budget` is a server startup flag, not a
request field, so it is intentionally **not** modeled as `BUDGET`.
`NaruOllamaProvider` already parses `/api/show`; llama.cpp has no equivalent
wired in.

**Plan sketch**

1. Confirm what `/props` (and `/v1/models`) exposes on recent builds; if it
   reports template or reasoning capability, add autodetection in the llama.cpp
   provider.
2. Until confirmed, keep `toggle` and require
   `--thinking-capability=...` for anything richer.
3. Do not add a budget axis for the server startup flag; document the
   distinction in the mapping doc.

**Acceptance.** Autodetect either returns a documented capability or is absent
from the lookup path; a user-declared capability on a local registration still
wins; no request field is invented.

**Files.** local provider (`AbstractOpenAICompatProvider` subclass for
llama.cpp), `NaruThinkingPresets.java`, mapping doc.

---

## T6 User preset override file: validation and feedback

**Context.** `NaruThinkingPresets.loadUserPresets()` silently ignores a broken
file or a row with an invalid capability declaration, because a bad preset must
never break a model call.

**Plan sketch**

1. Record load problems (path + line/row + message) and expose them through a
   `problems()` accessor.
2. Print them once in `/thinking` (warning) and in `/model show`.
3. Keep the silent fallback for calls: a broken file never throws.

**Acceptance.** A malformed fixture produces a readable warning naming the
file and row; built-ins still answer; no exception escapes into a model call.

**Files.** `NaruThinkingPresets.java`, `NaruThinkingDirective.java`,
`NaruThinkingPresetsTest.java`.

---

## T7 Policy scope and UI surfacing

**Context.** `--policy=lenient|strict` is stored per task
(`NaruThinkingPolicy.POLICY_KEY`). There is no session/global default and the
desktop control does not indicate which policy is active.

**Plan sketch**

1. Add session/global fallback for the policy, mirroring the setting precedence
   (task > session > global > lenient).
2. Show `policy: strict` in the control tooltip/status when it is not lenient.
3. Ensure strict errors are shown the same way from console, UI and programmatic
   callers (they already all read `resolution.error()`).

**Acceptance.** Setting the policy at session level applies to new tasks; a
strict coercion in the UI shows the error and leaves the stored value
unchanged; tests cover all three scopes.

**Files.** `NaruThinkingPolicy.java`, `NaruThinkingSupport.java`,
`ThinkingControl.java`, `NaruThinkingDirective.java`.

---

## T8 Configurable rank-to-budget table

**Context.** Ranks map to budgets through `NaruThinkingTuning`
(key `model.thinking.levelBudgets`, defaults 1k/4k/8k/16k/32k), clamped to the
model range. The prompt mentioned `model.thinking.rankBudgets` as an example;
v2 kept the existing key rather than introducing a second one.

**Plan sketch**

1. Decide whether to rename to `rankBudgets` (with a read-only alias for the old
   key) or keep `levelBudgets` and document it.
2. Add per-capability overrides (`;map=` already maps ranks to native values;
   consider `;budget-map=minimal=1024,...` if a model needs it).
3. Show the effective budget in `/thinking` for a rank on a budget model.

**Acceptance.** A config override changes the resolved budget; clamping still
marks `COERCED`; an invalid table falls back to defaults with a warning.

**Files.** `NaruThinkingTuning.java`, `NaruThinkingCapability.java` (if
per-capability mapping is added), mapping doc.

---

## T9 Desktop focus tests under a real window manager

**Context.** `app/naru-desktop/src/test/.../ComposerAreaTest` has 12 assertions
that call `awaitFocus` and fail in this environment with `the composer never
became the focus owner`. The test builds `ComposerArea` directly; neither it nor
its focus logic is touched by thinking control. 3 of its 15 tests pass, and the
other 340 desktop tests pass. `DISPLAY=:1` is KWin/Wayland via XWayland, and
`requestFocusInWindow` is not granted to an inactive test frame.

**Plan sketch (pick one, in order of preference)**

1. Run the suite in CI under a real WM (or a virtual display with a WM started,
   not bare Xvfb), so `toFront`/`requestFocus` land.
2. If the environment cannot provide that, add a **narrow** assumption: skip
   only the focus-dependent assertions when focus cannot be acquired after the
   existing retry window, keeping all non-focus assertions.
3. Do not weaken `awaitFocus` to always pass; that would hide real focus
   regressions.

**Acceptance.** Full desktop suite passes in a supported environment; the skip
path (if used) is explicit in the test report and does not affect any
completion/keyboard assertion that does not need focus.

**Files.** `app/naru-desktop/src/test/java/net/thevpc/naru/desktop/ui/ComposerAreaTest.java`,
CI configuration.

---

## T10 Autodetection-complete test for the single lookup

**Context.** v2 proves the resolver and UI lookup return the same capability
after a model switch with a registration
(`uiLookupAndResolverSeeTheSameCapabilityAfterAModelSwitch`). It does not have a
dedicated test for "same object after a background probe completes".

**Plan sketch**

1. Use the scripted/stub provider to make `allowProbe=true` return a capability
   different from the preset.
2. Assert the event published after the probe carries the same capability the
   next resolver call uses, and that the warning is announced once.
3. Assert no probe happens when a cached capability exists.

**Acceptance.** One test for cached, one for probed; no duplicate warning
across the two events.

**Files.** `test/naru-agent-test/.../NaruThinkingSettingsTest.java`,
`NaruThinkingSupport.java` (test seam only if needed).

---

## T11 Kimi / DeepSeek tool-loop hardening

**Context.** v2 replays assistant `reasoning_content` for DeepSeek and Kimi when
configured (new `includeReasoningContent` flag on the OpenAI-compatible
serializer), which is required when a request carries tools. Two open points are
provider-side and not covered by unit tests.

**Plan sketch**

1. Live-verify a multi-turn tool loop against DeepSeek and Kimi with thinking
   on: the assistant turn must carry `reasoning_content` unchanged, and
   `max_tokens` must be large enough (Kimi docs suggest at least 16000).
2. Check whether Kimi's `thinking: {"type":"enabled","keep":"all"}` preserved
   mode is needed for long tool loops; if yes, add it as a capability fact, not
   a user setting.
3. Audit other OpenAI-compatible providers that require the same replay
   (NVIDIA NIM, OpenRouter upstream) and enable the flag per verified pattern.

**Acceptance.** A captured request fixture per provider shows the field where
required and its absence where not; a live/scripted tool loop succeeds without
HTTP 400.

**Files.** `NaruOpenAiRequestSerializer.java`, `NaruDeepSeekThinkingWire.java`,
`NaruKimiThinkingWire.java`, `NaruThinkingPresets.java`, wire tests.

---

## T12 UI polish deferred from v2

**Context.** The control already shows fixed stops, `default (on/off)`,
approximate/ignored markers, the effective native request and warnings, and
disables depth only for `THINKING_ONLY`.

**Deferred polish**

- Native-value dropdown currently reuses one list; give effort and mode their
  own groups so `native:mode=` vs `native:` is obvious.
- Show `approximate`/`coerced` per axis beside the control, not only in the
  tooltip.
- Remember the last budget/native entered per model, so switching models does
  not lose the typed value.
- A "source" chip (`task`/`session`/`model default`/`none`) next to the label.

**Acceptance.** No extra API calls; all values still go through
`NaruTask.thinking(...)`; no-op sets still publish nothing.

**Files.** `ThinkingControl.java`, `InputPane.java`.

---

## T13 Docs and screenshots

**Context.** `documentation/thinking-control-mapping.md` is the reference. The
desktop controls and `/thinking` output are not illustrated.

**Plan sketch**

1. Add a short user-guide section with the console output and the control's
   states (`default (on)`, `(approximate)`, `(ignored)`, depth-disabled).
2. Add terminal transcripts for `/thinking`, `/thinking --policy=strict`,
   `/start --thinking=off`, and `/model add --thinking-capability=...`.
3. Add a "how to add a model without a release" recipe pointing at
   `thinking-presets.tson`.

**Acceptance.** Docs match the code's actual strings; no screenshot shows a
value the grammar rejects.

**Files.** `documentation/user-guide/`, `documentation/thinking-control-mapping.md`.
