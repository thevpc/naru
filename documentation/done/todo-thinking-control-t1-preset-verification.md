# T1 Verify and finish the provider preset table — done

Moved out of `todo/todo-thinking-control.md` on 2026-12-25.

## The question the item asked

> The preset table was documentation-derived; no provider had been contacted.
> Verify the open rows live or mark them explicitly unverified with the reason,
> add golden tests per provider family, and keep unknown models falling through
> to `NEVER/NONE`.

## Live probe (credential-safe, 2026-12-25)

The temporary probe harness lived outside the repo and read keys from the
environment; no keys or response secrets were written. Verified live:

| Provider | Result |
|---|---|
| OpenRouter | 200 on openai/gpt-5.6-sol (`effort low/none`), openai/gpt-6-astra (`minimal`), anthropic/claude-sonnet-5.5 (`high`), google/gemini-3.8-flash (`minimal`), deepseek/deepseek-v4-pro (`high`, reasoning returned), x-ai/grok-4.7 (`xhigh`, reasoning returned), qwen/qwen3.8-flash (`enabled` + `effort none`), moonshotai/kimi-k2.6 (`enabled`). |
| Gemini native | `gemini-2.5-flash`: `thinkingBudget` 0/1024/24576/-1 all 200, `thoughtsTokenCount` observed. `gemini-2.5-pro` returned 404 "no longer available to new users". `gemini-3.5-flash`: `minimal`/`medium`/`high` 200; `gemini-3.8-flash`: `minimal` rejected 400, `low` 200; `gemini-4-hydrogen`: `low`/`medium` 200. |
| NVIDIA NIM | `qwen/qwen4-35b-a3b`: `chat_template_kwargs.enable_thinking` true -> 200 + `reasoning_content` + `reasoning_tokens=16`; false -> 200 with `reasoning_tokens=0`. `moonshotai/kimi-k3.1-pro` timed out twice; other preset models were not listed by `/v1/models`. |
| Ollama (local) | `/api/show` shape confirmed: `thinking: {values:[...], default:...}`; `qwen3.8:32k` -> `[false,low,medium,xhigh]` default `medium`; `qwen3-coder:30b` -> `[false]` default `false`; `muse-glimmer:30b` -> `[false,low,medium,high,max]` default `high`. |
| Mistral | `/v1/models` listed `mistral-medium-3-5`, dotted alias `mistral-medium-3.5`, `mistral-small-2603`; chat calls returned 429 rate limit exceeded (unverified behavior). |

Unavailable rows and exact reasons are recorded in the matrix of
`documentation/thinking-control-mapping.md`: DeepSeek `402 insufficient_balance`,
xAI `403 no credits`, Groq key `401 invalid_api_key`, Mistral `429`, no keys for
OpenAI/Anthropic/Cerebras/Moonshot/DashScope, NVIDIA Kimi timeout, Gemini 2.5 Pro
404, and missing local Ollama gpt-oss/deepseek-r1 models. Every built-in row is
now either verified or explicitly marked unverified with its date/reason.

## Shipped

- **Preset rows (additive, verified)**
  - `gemini-3.8*` row with `low/medium/high` because live `gemini-3.8-flash`
    rejects `minimal` while `gemini-3.5-flash` accepts it.
  - `mistral-medium-3.5*` dotted alias row so the live `/v1/models` id does not
    fall through.
  - `kimi-k3.2*` row (`low/medium/high/xhigh/max`, default `max`) from updated
    Kimi model docs, keeping the `kimi-k3*` row for K3/K3.1 Pro.
- **Ollama `/api/show` metadata**
  - `NaruOllamaProvider.parseThinkingMetadata` now honors the reported boolean
    or string `default` and the boolean `false` off entry (`canDisable`), in
    addition to parsing named levels.
  - A successful `/api/show` result is authoritative in protocol capabilities
    and in `NaruThinkingSupport.lookup`: a model reporting `[false]` (e.g.
    `qwen3-coder:30b`) no longer inherits the generic `qwen3*` toggle preset,
    and a model reporting levels uses that ladder. Legacy plain toggle keeps a
    richer preset (e.g. gpt-oss ladder).
- **Golden tests**
  - `NaruThinkingPresetsTest` adds provider-family golden coverage for
    `default`, `off`, rank, `budget:` and `native:` where meaningful across all
    families, plus the additive rows and unknown-model `null` fallback.
  - New `NaruOllamaThinkingMetadataTest` covers the live-observed metadata
    shapes, default/canDisable parsing, and `/api/show` winning over presets.
- Mapping doc updated with per-row verified/unverified status, reasons, and the
  2026-12-25 probe findings.

## Gate

| Run | Result |
| --- | --- |
| `NaruThinkingPresetsTest` | **11 tests, green** |
| `NaruOllamaThinkingMetadataTest` | **4 tests, green** |
| `mvn -o -B -ntp install` (full reactor, offline) | **BUILD SUCCESS** (a first run hit the existing flaky `InputPaneLayoutTest`; its rerun and the full reactor passed) |
