# T5 llama.cpp / local OpenAI-compatible capability probe — done

Moved out of `todo/todo-thinking-control.md` on 2026-12-25.

## The question the item asked

> The preset is a toggle with no probe. `chat_template_kwargs` is
> template-dependent, and `--reasoning-budget` is a server startup flag, not a
> request field, so it is intentionally **not** modeled as `BUDGET`.
> `NaruOllamaProvider` already parses `/api/show`; llama.cpp has no equivalent
> wired in.

## Confirmed against recent llama.cpp (verified 2026-12-25)

- `GET /props?model=<id>&autoload=false` reports `chat_template` and
  `chat_template_caps`. `chat_template_caps` exposes `supports_reasoning_effort`,
  `reasoning_effort_levels` and `reasoning_effort_rejected` (llama.cpp PR #31271,
  2026-10-27; `tools/server/README.md`, `common/jinja/caps.h`).
- `/v1/chat/completions` accepts the documented top-level `reasoning_effort`
  field; `none` (or `off`) disables reasoning, and other values are checked
  against the template's reported/rejected levels.
- `chat_template_kwargs.enable_thinking` is documented for templates that use
  `enable_thinking`.
- `/v1/models` does not report template metadata. `--reasoning-budget` remains a
  server startup flag, not a per-request field.

## Shipped

- **Probe in `NaruLlamaCppProvider`**
  - `resolveCapabilities` asks `GET /props?model=…&autoload=false` with short
    connect/read timeouts and caches the result per endpoint+model.
  - A non-empty `chat_template_caps.reasoning_effort_levels` becomes a ladder
    capability (`toggle` thinking plus those verified levels, default off,
    disable via `none`, wire `chat-template-reasoning-effort`).
  - Without level caps, a `chat_template` containing `enable_thinking` becomes
    the documented toggle (`chat-template-enable-thinking`).
  - An empty/older `/props`, an unreachable endpoint or a sleeping server leaves
    the existing generic toggle preset in charge; no exception escapes.
  - `cachedCapabilities` exposes the resolved facts so `NaruThinkingSupport`
    can use them on the next lookup without another network round.
  - `thinkingWire` and `createDefaultProtocol` now install the provider's chosen
    serializer (previously llama.cpp's override of `createDefaultProtocol` used
    the default serializer and would have ignored thinking entirely).
- **New wire `NaruChatTemplateReasoningEffortWire`** (`chat-template-reasoning-effort`)
  - Sends top-level `reasoning_effort` with a reported level; `off`/disabled
    sends `none`; a default with `thinksByDefault=false` also sends `none`.
  - Never sends `reasoning_budget` or invents a `budget` axis.
- **Declared capability precedence**
  - `AbstractNaruModelProvider.declaredThinkingCapability` now reads the
    registration field name `thinkingCapability` first, keeping the legacy
    provider-level `thinking` spelling as fallback. A declared ladder selects
    the effort wire; a declared toggle selects the template-enable wire; an
    explicit `;wire=...` still wins.
  - `AbstractOpenAICompatProvider.applyCapabilityOverrides` keeps a detected
    llama.cpp capability ahead of the generic preset, matching Ollama's
    precision rule.
- **Docs** — updated the llama.cpp row and caveats in
  `documentation/thinking-control-mapping.md` with verification date/source and
  the startup-flag distinction.

## Tests

- New `NaruLlamaCppProviderThinkingTest` (7 tests) with a loopback HTTP server:
  - `/props` ladder detection, query shape (`model` + `autoload=false`), cache
    reuse, top-level `reasoning_effort` request field, explicit default `none`,
    and no `chat_template_kwargs`/`reasoning_budget`;
  - template `enable_thinking` detection and `chat_template_kwargs` request;
  - older/empty `/props` and unreachable endpoint falling back to the preset;
  - registration-declared `thinkingCapability` and legacy `thinking` param
    winning over probe detection;
  - malformed/duplicate level entries normalized.
- `NaruThinkingSettingsTest.aDeclaredCapabilityOnALocalRegistrationStillWins`
  verifies the registration declaration wins in `NaruThinkingSupport.lookup`.
- Existing `NaruThinkingWireTest` stays green.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl modules/llama-cpp/naru-llama-cpp-impl -Dtest=NaruLlamaCppProviderThinkingTest test` | **7 tests, all green** |
| `mvn -o -B -ntp -pl modules/llm-models/naru-llm-models-impl -Dtest=NaruThinkingWireTest test` | **21 tests, all green** |
| `mvn -o -B -ntp -pl test/naru-agent-test -Dtest=NaruThinkingSettingsTest test` | **29 tests, all green** |
| `mvn -o -B -ntp install` (full reactor, offline) | **BUILD SUCCESS** (a first run hit the existing flaky `NaruWorkspaceSessionsTest.concurrentSessionChurnIsSafe`; rerun of that class and the full reactor passed) |
