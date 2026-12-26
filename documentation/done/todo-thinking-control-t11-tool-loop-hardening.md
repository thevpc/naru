# T11 Kimi / DeepSeek tool-loop hardening — done

Moved out of `todo/todo-thinking-control.md` on 2026-12-25.

## The question the item asked

> Verify multi-turn tool loops for DeepSeek and Kimi with thinking on (assistant
> `reasoning_content` replayed unchanged, enough `max_tokens`), decide whether
> Kimi's preserved thinking mode is needed for long tool loops, and audit other
> OpenAI-compatible providers for required replay.

## What was possible live

- **Direct DeepSeek**: `DEEPSEEK_API_KEY` exists but live calls return HTTP 402
  `insufficient_balance_error`, so direct live verification is blocked by account
  balance.
- **Direct Kimi**: no `MOONSHOT_API_KEY` in the environment.
- **OpenRouter upstream (live, 2026-12-25)**: a two-turn tool loop (`get_value`
  -> `alpha=42`) succeeded with HTTP 200 on both `moonshotai/kimi-k2.6`
  (`reasoning.enabled`) and `deepseek/deepseek-v4-pro`
  (`reasoning.effort=high`), without replaying `reasoning_content` in the second
  request. This confirms OpenRouter's current upstream path does not need the
  replay field.
- **Kimi docs check (2026-12-25)**:
  - K3 / K3.1 Pro always reason, use top-level `reasoning_effort`, do not accept
    `thinking`, and require the complete assistant message including
    `reasoning_content` to be passed back for tool loops.
  - K2.6 thinking is on by default; `thinking.keep:"all"` enables Preserved
    Thinking across turns, and tool loops require `reasoning_content` replay.
  - K2.5 does not support `thinking.keep`; K2.7 code always preserves thinking
    and its thinking object can be omitted.
  - Docs recommend `max_tokens >= 16000` and no explicit temperature for Kimi
    tool loops.
- **DeepSeek / NVIDIA**: DeepSeek and NVIDIA's hosted DeepSeek rows keep the
  replay requirement. NVIDIA Kimi/Qwen and OpenRouter do not replay (OpenRouter
  verified live above).

## Shipped

- **Kimi Preserved Thinking capability fact**
  - `NaruKimiThinkingWire` adds `thinking.keep:"all"` only when thinking is
    enabled and the model id starts with `kimi-k2.6`; K2.5 never receives it,
    and K3 uses the OpenAI `reasoning_effort` wire instead.
- **Default sends nothing**
  - `NaruKimiThinkingWire`, `NaruDeepSeekThinkingWire`,
    `NaruChatTemplateThinkingWire` and `NaruChatTemplateEnableThinkingWire` no
    longer write `disabled`/`false` on a `default` request; explicit `off` still
    writes it. This keeps provider defaults intact (e.g. K2.6 on by default).
- **Kimi K3.2 preset** — additive row `kimi-k3.2*` with
  `low/medium/high/xhigh/max` (default `max`) from current Kimi docs.
- **Replay policy tests**
  - New `NaruOpenAiReplayPolicyTest` captures the per-provider matrix:
    DeepSeek=true, Kimi=true, NVIDIA DeepSeek=true, NVIDIA Kimi/Qwen=false,
    OpenRouter=false, OpenAI=false.
  - New `NaruReplayToolLoopTest` runs scripted two-turn tool loops against a
    local HTTP server for DeepSeek and Kimi K2.6: the first response returns a
    tool call with `reasoning_content`, and the second request must replay
    `reasoning_content` unchanged, carry the tool call, set `max_tokens:16000`
    (as configured), use DeepSeek thinking/effort, and send `keep:"all"` for K2.6.
  - `NaruThinkingWireTest` adds Kimi K2.6/K2.5 replay + keep tests and asserts
    default requests write no provider thinking field.
- Docs updated in `documentation/thinking-control-mapping.md` with Kimi K3.2
  row, K2.6/K3 tool-loop behavior, max_tokens guidance, and live/unavailable
  probe status.

## Gate

| Run | Result |
| --- | --- |
| `NaruOpenAiReplayPolicyTest` | **1 test, green** |
| `NaruReplayToolLoopTest` | **2 tests, green** |
| `NaruThinkingWireTest` | **23 tests, green** |
| `NaruThinkingPresetsTest` + `NaruOllamaThinkingMetadataTest` | **11 + 4 tests, green** |
| `mvn -o -B -ntp install` (full reactor, offline) | **BUILD SUCCESS** |
