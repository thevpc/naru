# Thinking control v2: portable setting and adapter capability

Last verification: **2026-12-25** for the llama.cpp probe; other provider rows
as of **2026-12-06**. Provider facts and model names change; the preset table
is data and can be overridden without a release.

## The portable setting

Users, routines, config and persistence see only this:

```
default | off | auto
minimal | low | medium | high | max        (ranks 1..5)
budget:<tokens>
native:<value> | native:effort=<value> | native:mode=<value>
```

`minimal..max` are NARU-owned ranks, not provider vocabulary. A bare number is
rejected; old persisted numbers are read as `budget:<n>` by the storage reader.
`native:` is the escape hatch and is validated against the model's declared
native modes/effort levels.

`default` sends nothing. `off` asks for no thinking. `auto` means “let the model
choose”, implemented where the model has adaptive thinking or a dynamic budget.

## The adapter capability

Two independent axes plus facts:

| Axis | Values |
|---|---|
| thinking | `NONE`, `TOGGLE`, `MODES(provider names, default)` |
| depth | `NONE`, `LADDER(provider names, default, scope)`, `BUDGET(min,max,default,dynamic,scope)` |

Depth scope is `THINKING_ONLY` or `WHOLE_RESPONSE`. Facts: `reasoning`
(`NEVER/OPTIONAL/ALWAYS`), `thinksByDefault`, `canDisable`, `noneIsOff`,
`exposure`, optional explicit rank mapping and wire adapter id.

Capability lookup order:

1. explicit registration `--thinking-capability=...`;
2. cached provider autodetection;
3. preset table (built-in + user override);
4. `NEVER/NONE`.

`NaruThinkingSupport.lookup(...)` is the single lookup used by the resolver,
directive, model-switch path and desktop control.

### Registration declaration

```text
none | toggle | modes:a,b[:default] | ladder:a,b,c[:default] | budget:min-max[:default][:dynamic]
```

Followed by `;` modifiers:

```text
reasoning=never|optional|always
can-disable | cannot-disable
thinks-by-default | thinks-by-default=false
scope=whole | scope=thinking
none-is-off
wire=<adapter-id>
map=minimal=low,low=medium,max=high
depth=ladder:a,b:default | depth=budget:min-max:default:dynamic
exposure=native|inline-tags|summary|hidden
```

Example: `toggle;depth=ladder:low,high,max:high;reasoning=optional;thinks-by-default`.

## User preset override

`.naru/local/config/thinking-presets.tson` and
`.naru/config/thinking-presets.tson` (project and user home) are merged after the
built-ins; the last matching row wins:

```tson
{
  presets: [
    {
      provider: "ollama",
      model: "my-model*",
      capability: "toggle;depth=ladder:low,medium,high:medium",
      wire: "ollama-native",
      asOf: "2026-12-06"
    }
  ]
}
```

`provider` and `model` are globs. The explicit registration declaration always
wins over the file.

## Resolution

1. Resolve the thinking axis (off/on/mode), then the depth axis.
2. Tag each axis `EXACT`, `APPROXIMATE`, `COERCED` or `IGNORED`.
3. `APPROXIMATE` is informational. `COERCED`/`IGNORED` warn under `LENIENT` and
   error under `STRICT`. Unknown `native:` values are input errors under both.
4. Ranks map to a ladder by exact name, then explicit rank map, then
   `round_half_down(rank * (n-1) / 4)`.
5. Ranks map to budgets through the default table `1k, 4k, 8k, 16k, 32k` (override
   with `model.thinking.levelBudgets=low:1024,medium:8192,high:16384`; malformed
   entries warn and are ignored, and clamping still reports `COERCED`).
   `model.thinking.rankBudgets` is not a second key.
6. A persisted value that no longer applies warns and falls back to `default`;
   it never throws on load.

## Verified matrix

Status is either `verified` with the date and live/doc evidence, or explicitly
`unverified` with the credential/service/model reason observed on **2026-12-25**.

| Provider / protocol | Model patterns | Capability | Wire | Verified / source |
|---|---|---|---|---|
| OpenAI Chat Completions | `gpt-6*` | depth ladder low..max, scope thinking | `reasoning_effort` | **unverified 2026-12-25**: no `OPENAI_API_KEY`; docs https://platform.openai.com/docs/guides/reasoning |
| OpenAI | `gpt-5.6*` | ladder includes none | `reasoning_effort` | **unverified 2026-12-25**: no `OPENAI_API_KEY`; docs https://platform.openai.com/docs/models |
| OpenAI | `gpt-5*`, `o1*`, `o3*`, `o4*` | ladder minimal..high | `reasoning_effort` | **unverified 2026-12-25**: no `OPENAI_API_KEY` |
| OpenRouter | family patterns | depth ladder / toggle | `reasoning:{effort,max_tokens,enabled}` | **verified 2026-12-25** via live calls: openai/gpt-5.6-sol (effort low/none) and gpt-6-astra (minimal); anthropic/claude-sonnet-5.5 (high); google/gemini-3.8-flash (minimal); deepseek/deepseek-v4-pro (high); x-ai/grok-4.7 (xhigh); qwen/qwen3.8-flash (enabled + effort none); moonshotai/kimi-k2.6 (enabled) all returned 200; https://openrouter.ai/docs/use-cases/reasoning-tokens |
| Groq | `gpt-oss*`, `qwen/*`, `muse*` | ladder | `reasoning_effort` | **unverified 2026-12-25**: `GROQ_API_KEY` rejected (401 `invalid_api_key`); docs https://console.groq.com/docs/reasoning |
| Cerebras | `gpt-oss*`, `qwen*`, `gemma*` | ladder, model-specific none | `reasoning_effort` | **unverified 2026-12-25**: no `CEREBRAS_API_KEY`; docs https://inference-docs.cerebras.ai/capabilities/reasoning |
| Gemini 2.5 native | `gemini-2.5*` | depth budget 0..24576, dynamic | `thinkingConfig.thinkingBudget` + `includeThoughts` | **verified 2026-12-25** on `gemini-2.5-flash`: budget `0` (off), `1024`, `24576` and dynamic `-1` accepted; `thoughtsTokenCount` + thought parts observed. `gemini-2.5-pro` returned 404 "no longer available to new users" for this account. https://ai.google.dev/gemini-api/docs/thinking |
| Gemini 3 native | `gemini-3*` | depth ladder minimal..high | `thinkingConfig.thinkingLevel` | **verified 2026-12-25** on `gemini-3.5-flash`: `minimal`, `medium`, `high` returned 200 (low timed out); `gemini-3.8-flash` rejects `minimal` with 400. https://ai.google.dev/gemini-api/docs/thinking |
| Gemini 3.8 native | `gemini-3.8*` | depth ladder low..high | `thinkingConfig.thinkingLevel` | **verified 2026-12-25** additive row: `minimal` rejected (400), `low` accepted; `medium`/`high` hit transient 503 (not rejected by schema). |
| Gemini 4 native | `gemini-4*` | depth ladder low..xhigh | `thinkingConfig.thinkingLevel` | **unverified 2026-12-25 (partial)**: `low`/`medium` accepted on `gemini-4-hydrogen`; `high`/`xhigh` got transient 503/timeout and later quota 429. |
| Anthropic Sonnet 5.5 | `claude-sonnet-5-5*` | thinking modes adaptive/between_tools; depth ladder whole-response | `thinking.type` + `output_config.effort` | **unverified 2026-12-25**: no `ANTHROPIC_API_KEY`; docs https://platform.claude.com/docs/en/build-with-claude/effort |
| Anthropic Opus 5.5/Fable/Mythos | patterns | modes adaptive; cannot disable | `thinking.type` + `output_config.effort` | **unverified 2026-12-25**: no `ANTHROPIC_API_KEY`; docs https://platform.claude.com/docs/en/build-with-claude/thinking |
| Anthropic 4.x extended | `claude-*` fallback | toggle + budget, max_tokens > budget | `thinking:{type:enabled,budget_tokens}` | **unverified 2026-12-25**: no `ANTHROPIC_API_KEY` |
| DeepSeek | `deepseek-flash*`, `deepseek-v4-pro*` | toggle + ladder low/high/max, default high | `thinking.type` + `reasoning_effort` | **unverified 2026-12-25**: key exists but live calls returned 402 `insufficient_balance_error`; docs https://api-docs.deepseek.com/guides/thinking_mode/ |
| xAI Grok 4.7/4.6/4.5 | patterns | always reasons, ladder, cannot disable | `reasoning_effort`; strips `stop` | **unverified 2026-12-25**: key exists but calls returned 403 `permission-denied` (no credits/licenses); docs https://docs.x.ai/docs/guides/reasoning |
| xAI Grok 4.3 | pattern | optional, ladder none/low/medium, noneIsOff | `reasoning_effort` | **unverified 2026-12-25**: same xAI account 403 no credits |
| xAI 4.20 multi-agent | pattern | axes none | nothing (effort means agent count) | **unverified 2026-12-25**: same xAI account 403 no credits |
| Mistral Large 4 | `mistral-large-4*` | always reasons, ladder, cannot disable | `reasoning_effort` | **unverified 2026-12-25**: model not listed by `/v1/models`; key calls returned 429 rate limit; docs https://docs.mistral.ai/capabilities/reasoning/ |
| Mistral Medium 3.5 | `mistral-medium-3-5*`, `mistral-medium-3.5*` | toggle + fused ladder none/high | `reasoning_effort` | **unverified 2026-12-25**: both ids are listed by live `/v1/models` (additive dotted alias added), but key calls returned 429 `rate_limit exceeded` |
| Mistral Small 4 | `mistral-small-2603*` | toggle + fused ladder none/high | `reasoning_effort` | **unverified 2026-12-25**: id listed live, but key calls returned 429 rate limit |
| Mistral GLM 5.3 | `zai-glm-5-3*` | always reasons, ladder low/high/max | `reasoning_effort` | **unverified 2026-12-25**: model not listed by `/v1/models`; key calls returned 429 rate limit |
| Kimi K2.6/K2.5 | patterns | toggle, thinks by default; K2.6 adds `keep:"all"` for Preserved Thinking | `thinking.type` (+ `thinking.keep` on K2.6) | **unverified 2026-12-25**: no `MOONSHOT_API_KEY`; docs https://platform.kimi.ai/docs/api/models-overview.md and thinking-models guide |
| Kimi K2 thinking / K2.7 code | patterns | always reasons, axes none | nothing | **unverified 2026-12-25**: no `MOONSHOT_API_KEY` |
| Kimi K3 / K3.1 Pro | `kimi-k3*` | always reasons, ladder low/high/max, default max | `reasoning_effort` | **unverified 2026-12-25**: no `MOONSHOT_API_KEY`; docs https://platform.kimi.ai/docs/guide/use-reasoning-effort.md |
| Kimi K3.2 Flash | `kimi-k3.2*` | always reasons, ladder low/medium/high/xhigh/max, default max | `reasoning_effort` | **unverified 2026-12-25**: no `MOONSHOT_API_KEY`; additive row from https://platform.kimi.ai/docs/api/models-overview.md |
| NVIDIA DeepSeek V4 Flash | `deepseek-ai/deepseek-v4-flash*` | optional, ladder none/high/max | `reasoning_effort` | **unverified 2026-12-25**: model not listed by `/v1/models` for this key; https://docs.api.nvidia.com/nim/reference/deepseek-ai-deepseek-v4-flash-infer |
| NVIDIA DeepSeek V4 Pro | `deepseek-ai/deepseek-v4-pro*` | toggle | `chat_template_kwargs.thinking` | **unverified 2026-12-25**: model not listed by `/v1/models` for this key; https://docs.nvidia.com/nim/large-language-models/get-started/advanced/model-specific-deployment-considerations |
| NVIDIA Kimi | `moonshotai/kimi*` | toggle | `chat_template_kwargs.thinking` | **unverified 2026-12-25**: `moonshotai/kimi-k3.1-pro` is listed but two live calls timed out after 90 s |
| NVIDIA Qwen | `qwen/*` | toggle | `chat_template_kwargs.enable_thinking` | **verified 2026-12-25** on `qwen/qwen4-35b-a3b`: `enable_thinking:true` returned 200 with `reasoning_content` and `reasoning_tokens=16`; `false` returned 200 with no reasoning (`reasoning_tokens=0`) |
| NVIDIA GPT-OSS | `openai/gpt-oss*` | ladder low..high | `chat_template_kwargs.thinking` | **unverified 2026-12-25**: model not listed by `/v1/models` for this key |
| llama.cpp | any | `/props` probe: ladder from `chat_template_caps.reasoning_effort_levels`, else template toggle; default off | `reasoning_effort` (level or `none`) or `chat_template_kwargs.enable_thinking` | **verified 2026-12-25** via `/props` contract (T5, tests + docs) https://github.com/ggml-org/llama.cpp/blob/master/tools/server/README.md and `common/jinja/caps.h`; templates are probed at runtime |
| Ollama native — gpt-oss | `gpt-oss*` | toggle + ladder low/medium/high | `think: true|false|<level>` | **unverified 2026-12-25**: model not installed locally; `/api/show` metadata shape verified on other local models |
| Ollama native — qwen3 | `qwen3*` | toggle (+ per-model `/api/show` metadata) | `think: true|false|<level>` | **verified 2026-12-25** on local Ollama `/api/show`: `qwen3.8:32k` reports `thinking.values=[false,low,medium,xhigh]` default `medium`; `qwen3-coder:30b` reports `values=[false]` default `false` (no thinking); `muse-glimmer:30b` reports `[false,low,medium,high,max]` default `high`. https://docs.ollama.com/capabilities/thinking |
| Ollama native — deepseek-r1 | `deepseek-r1*` | toggle | `think: true|false` | **unverified 2026-12-25**: model not installed locally |
| Qwen/DashScope | `qwen3*`, `qwen-plus/max/turbo*` | toggle | `enable_thinking` | **unverified 2026-12-25**: no `DASHSCOPE_API_KEY`; docs https://www.alibabacloud.com/help/en/model-studio/deep-thinking (OpenRouter qwen/* row tested separately) |
| GitHub Models | any | axes none | nothing | **retired 2026-07-30**, https://docs.github.com/en/github-models/prototyping-with-ai-models |
| Colibri/generic custom | any | axes none unless declared | declared adapter only | n/a (no provider preset claim) |

## Unverified / deliberately limited

- **Audit 2026-12-26.** Every row above was re-audited: verified rows keep their dated live/doc
  evidence, and every unverified row names its credential/service/model blocker. No new live
  claim was added because credentials and service blockers did not change; the 2026-12-25
  observations remain the dated source for those rows.

- **Live probe coverage (2026-12-25).** Keys came from the environment only;
  the probe harness is not committed and secrets were never printed. Live
  responses were obtained from OpenRouter, Gemini native (`2.5-flash`,
  `3.5-flash`, `3.8-flash`, `4-hydrogen`) and NVIDIA (`qwen/qwen4-35b-a3b`),
  plus local Ollama `/api/show`. Live access was unavailable for the other rows:
  DeepSeek `402 insufficient_balance_error`, xAI `403 permission-denied` (no
  credits), Mistral `429 rate_limit exceeded`, Groq key `401 invalid_api_key`,
  NVIDIA Kimi timeouts, Gemini `2.5-pro` 404 for new users, and no keys for
  OpenAI, Anthropic, Cerebras, Moonshot Kimi or DashScope Qwen. Missing models
  in the live `/v1/models` listings are noted row-by-row above; re-run the probe
  when credits/keys are available.
- **Gemini 3.8** is an additive row because live `gemini-3.8-flash` rejected
  `thinkingLevel=minimal` with 400 while `gemini-3.5-flash` accepted it. **Gemini
  4** `low`/`medium` were accepted; `high`/`xhigh` remain unverified because of
  transient 503/timeout then quota 429.
- **Ollama `/api/show`** reports `thinking: {values:[…], default:true|false|"level"}`
  and `capabilities`; boolean `false` in `values` means the model can disable
  thinking, `[false]` alone means the model cannot think. The metadata is
  per-model, so the generic `qwen3*` preset is only a fallback; a successful
  `/api/show` result (including no-thinking or a concrete ladder) wins in the
  lookup and protocol capability.
- **Mistral aliases**: `/v1/models` on 2026-12-25 lists both
  `mistral-medium-3-5` and `mistral-medium-3.5`; the dotted spelling has an
  additive row so it does not fall through to the generic rows.
- **llama.cpp** is probed at `/props?model=…&autoload=false`: recent builds
  (verified 2026-12-25 against `tools/server/README.md` and `common/jinja/caps.h`,
  effort-level caps added by llama.cpp #31271 on 2026-10-27) report
  `chat_template_caps.supports_reasoning_effort` and
  `reasoning_effort_levels`. Those verified names become the ladder and are sent
  as the documented per-request top-level `reasoning_effort` (`none` disables).
  When only `chat_template` is reported, `enable_thinking` in the template maps
  to the documented `chat_template_kwargs.enable_thinking` toggle. Older builds
  or an unreachable/sleeping server fall back to the generic toggle preset.
  `/v1/models` does not report template metadata, and an explicit
  `--thinking-capability` on a registration still wins. The server startup flag
  `--reasoning-budget` is not a request field and is deliberately not modeled as
  a `budget` axis; a budget setting on a detected ladder is coerced to a
  reported level by the normal resolver.
- **NVIDIA NIM** per-model behaviour is inconsistent; verified `qwen/*` uses
  `chat_template_kwargs.enable_thinking`, while unverified Kimi/DeepSeek/OSS rows
  stay documented but not claimed as live verified.
- **Qwen** has only a documented toggle, not a request-time numeric budget
  (live OpenRouter upstream tested; direct DashScope unverified).
- **GitHub Models** is retired; explicit registration declarations still select
  the generic OpenAI wire, but the service endpoint no longer exists.

## Response-side work

- DeepSeek and Kimi require assistant `reasoning_content` replay when a request
  carries tools; NARU now adds it for those providers.
- Mistral’s reasoning responses use a chunk list; batch and stream parsers split
  `thinking` and `text`.
- xAI strips `stop` while reasoning is active; NARU never sends the penalty
  fields.
- Streaming final usage populates `thinkingTokens` from provider reasoning
  counts: `completion_tokens_details.reasoning_tokens` (OpenAI),
  `output_tokens_details.thinking_tokens` (Anthropic),
  `thoughtsTokenCount` (Gemini native); absent/unreported values stay unset.
- **Kimi K2.6 / K3 tool loops (2026-12-25).** K2.6 enables Preserved Thinking
  with `thinking.keep:"all"`; the wire adds it for `kimi-k2.6*` only (K2.5 does
  not support `keep`). K3/K3.1 and K2.7 always preserve thinking and require the
  complete assistant message (`reasoning_content` + `tool_calls`) to be
  replayed; K3 uses top-level `reasoning_effort` and does not accept `thinking`.
  NARU replays `reasoning_content` for `deepseek`, `kimi` and NVIDIA DeepSeek
  rows, and leaves it absent for OpenAI/OpenRouter/NVIDIA Kimi/Qwen. Kimi docs
  also recommend `max_tokens >= 16000` for long tool loops; set that through the
  model/registration `maxTokens` (e.g. `/model add ... --maxTokens=16000`).
  Direct live DeepSeek/Kimi calls were unavailable (`402 insufficient_balance`
  and no `MOONSHOT_API_KEY`); a live OpenRouter multi-turn tool loop on
  `moonshotai/kimi-k2.6` and `deepseek/deepseek-v4-pro` succeeded without HTTP
  400 and without replaying `reasoning_content`, and scripted local-server loops
  pin the direct DeepSeek/Kimi request shape.

## Console/UI

```
/thinking
/thinking off
/thinking high
/thinking budget:8192
/thinking native:mode=between_tools
/thinking --session high
/thinking --reset
/start --thinking=off review
/model add local --provider=ollama --thinking-capability="toggle;depth=ladder:low,medium,high:medium" --thinking-default=medium
```

The UI shows the source chip (`task`, `session`, `model default`, `none`),
`default (on/off)`, all fixed stops with `(approximate)`/`(coerced)`/`(ignored)`
markers, the effective native request, per-axis exactness (`thinking: …` /
`depth: …`), and warnings. Depth is disabled while thinking is off only for
`THINKING_ONLY` scope. See the
[user guide](user-guide/content/thinking-control.md#6-desktop-control-states)
for the exact control states and console transcripts, including the
[preset-file recipe](user-guide/content/thinking-control.md#7-add-a-model-without-a-release).

Events: `THINKING_CHANGED` after persistence; a model switch resolves from cache
immediately or publishes a pending event then a probed event.
