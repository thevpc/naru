# Thinking control v2: portable setting and adapter capability

Last verification: **2026-12-06**. Provider facts and model names change; the
preset table is data and can be overridden without a release.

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
5. Ranks map to budgets through the default table `1k, 4k, 8k, 16k, 32k`
   (`model.thinking.rankBudgets` overrides), clamped to the model range.
6. A persisted value that no longer applies warns and falls back to `default`;
   it never throws on load.

## Verified matrix

| Provider / protocol | Model patterns | Capability | Wire | Verified / source |
|---|---|---|---|---|
| OpenAI Chat Completions | `gpt-6*` | depth ladder low..max, scope thinking | `reasoning_effort` | yes, https://platform.openai.com/docs/guides/reasoning |
| OpenAI | `gpt-5.6*` | ladder includes none | `reasoning_effort` | yes, https://platform.openai.com/docs/models |
| OpenAI | `gpt-5*`, `o1*`, `o3*`, `o4*` | ladder minimal..high | `reasoning_effort` | yes |
| OpenRouter | family patterns | depth ladder / toggle | `reasoning:{effort,max_tokens,enabled}` | yes, https://openrouter.ai/docs/use-cases/reasoning-tokens |
| Groq | `gpt-oss*`, `qwen/*`, `muse*` | ladder | `reasoning_effort` | yes, https://console.groq.com/docs/reasoning |
| Cerebras | `gpt-oss*`, `qwen*`, `gemma*` | ladder, model-specific none | `reasoning_effort` | yes, https://inference-docs.cerebras.ai/capabilities/reasoning |
| Gemini 2.5 native | `gemini-2.5*` | depth budget 0..24576, dynamic | `thinkingConfig.thinkingBudget` + `includeThoughts` | yes, https://ai.google.dev/gemini-api/docs/thinking |
| Gemini 3/4 native | `gemini-3*`, `gemini-4*` | depth ladder | `thinkingConfig.thinkingLevel` | yes |
| Anthropic Sonnet 5.5 | `claude-sonnet-5-5*` | thinking modes adaptive/between_tools; depth ladder whole-response | `thinking.type` + `output_config.effort` | yes, https://platform.claude.com/docs/en/build-with-claude/effort |
| Anthropic Opus 5.5/Fable/Mythos | patterns | modes adaptive; cannot disable | `thinking.type` + `output_config.effort` | yes, https://platform.claude.com/docs/en/build-with-claude/thinking |
| Anthropic 4.x extended | `claude-*` fallback | toggle + budget, max_tokens > budget | `thinking:{type:enabled,budget_tokens}` | yes |
| DeepSeek | `deepseek-flash*`, `deepseek-v4-pro*` | toggle + ladder low/high/max, default high | `thinking.type` + `reasoning_effort` | yes, https://api-docs.deepseek.com/guides/thinking_mode/ |
| xAI Grok 4.7/4.6/4.5 | patterns | always reasons, ladder, cannot disable | `reasoning_effort`; strips `stop` | yes, https://docs.x.ai/docs/guides/reasoning |
| xAI Grok 4.3 | pattern | optional, ladder none/low/medium, noneIsOff | `reasoning_effort` | yes |
| xAI 4.20 multi-agent | pattern | axes none | nothing (effort means agent count) | yes |
| Mistral Large 4 | `mistral-large-4*` | always reasons, ladder, cannot disable | `reasoning_effort` | yes, https://docs.mistral.ai/capabilities/reasoning/ |
| Mistral Medium 3.5 / Small 4 | patterns | toggle + fused ladder none/high | `reasoning_effort` | yes |
| Mistral GLM 5.3 | `zai-glm-5-3*` | always reasons, ladder low/high/max | `reasoning_effort` | yes |
| Kimi K2.6/K2.5 | patterns | toggle, thinks by default | `thinking.type` | yes, https://platform.kimi.ai/docs/api/models-overview.md |
| Kimi K2 thinking / K2.7 code | patterns | always reasons, axes none | nothing | yes |
| Kimi K3 | `kimi-k3*` | always reasons, ladder low/high/max, default max | `reasoning_effort` | yes, https://platform.kimi.ai/docs/guide/use-reasoning-effort.md |
| NVIDIA DeepSeek V4 Flash | pattern | optional, ladder none/high/max | `reasoning_effort` | yes, https://docs.api.nvidia.com/nim/reference/deepseek-ai-deepseek-v4-flash-infer |
| NVIDIA DeepSeek V4 Pro | pattern | toggle | `chat_template_kwargs.thinking` (documented effort silently ignored on hosted API) | yes, https://docs.nvidia.com/nim/large-language-models/get-started/advanced/model-specific-deployment-considerations |
| NVIDIA Kimi/Qwen | patterns | toggle | `chat_template_kwargs` | verified for toggle path |
| llama.cpp | any | toggle, default off | `chat_template_kwargs.enable_thinking` | partly, template-dependent, https://github.com/ggml-org/llama.cpp/tree/master/tools/server |
| Ollama native | `gpt-oss*`, `qwen3*`, `deepseek-r1*` | toggle (+ ladder for gpt-oss) | `think: true|false|<level>` | yes, https://docs.ollama.com/capabilities/thinking |
| Qwen/DashScope | `qwen3*`, `qwen-plus/max/turbo*` | toggle | `enable_thinking` | yes (toggle only), https://www.alibabacloud.com/help/en/model-studio/deep-thinking |
| GitHub Models | any | axes none | nothing | **service retired 2026-07-30**, https://docs.github.com/en/github-models/prototyping-with-ai-models |
| Colibri/generic custom | any | axes none unless declared | declared adapter only | n/a |

## Unverified / deliberately limited

- **GitHub Models** is retired; explicit registration declarations still select
  the generic OpenAI wire, but the service endpoint no longer exists.
- **llama.cpp** template kwargs are model/template dependent; the preset sends
  only when the user asks, and there is no reliable capability probe.
- **NVIDIA NIM** per-model behaviour is inconsistent; the preset prefers
  `chat_template_kwargs` where hosted `reasoning_effort` is reported ignored.
- **Qwen** has only a verified toggle, not a request-time numeric budget.

## Response-side work

- DeepSeek and Kimi require assistant `reasoning_content` replay when a request
  carries tools; NARU now adds it for those providers.
- Mistral’s reasoning responses use a chunk list; batch and stream parsers split
  `thinking` and `text`.
- xAI strips `stop` while reasoning is active; NARU never sends the penalty
  fields.
- Streaming final usage populates `thinkingTokens` from
  `completion_tokens_details.reasoning_tokens` (OpenAI). Protocols without a
  streaming parser or without a reasoning token report leave it unset.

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

The UI shows `default (on/off)`, all fixed stops with approximate/ignored
markers, the effective native request, and warnings. Depth is disabled while
thinking is off only for `THINKING_ONLY` scope.

Events: `THINKING_CHANGED` after persistence; a model switch resolves from cache
immediately or publishes a pending event then a probed event.
