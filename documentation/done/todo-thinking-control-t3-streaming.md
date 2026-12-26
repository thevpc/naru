# T3 Anthropic and Gemini streaming (plus streaming usage) — done

Moved out of `todo/todo-thinking-control.md` on 2026-12-25.

## The question the item asked

> Only OpenAI-compatible protocols and Ollama implement a streaming parser. Anthropic
> (`NaruModelProtocolAnthropicCompat`) and Gemini native are batch-only. Add streaming parsers
> analogous to `NaruOpenAiStreamParser`, read Anthropic
> `message_delta.usage.output_tokens_details.thinking_tokens` and Gemini
> `usageMetadata.thoughtsTokenCount`, keep absent values at `-1`, leave batch results unchanged,
> and feed `NaruStreamPipeline.thinkingTokens(...)` exactly once.

## Shipped

- **Anthropic**
  - `NaruAnthropicStreamParser` consumes Messages SSE events (`message_start`,
    `content_block_start/delta/stop`, `message_delta`, `message_stop`), handles text deltas,
    native thinking deltas, tool-use input JSON fragments, cache accounting (input + cache write +
    cache read normalization), stop reason, and `output_tokens_details.thinking_tokens`; absent
    thinking stays `-1`; calls `pipeline.thinkingTokens(...)` once before finishing.
  - `NaruModelProtocolAnthropicCompat.chatStream` streams through the new parser when the
    capability allows streaming.
  - `NaruAnthropicRequestSerializer` adds `stream: true` only for streaming requests; batch
    bodies stay unchanged.
- **Gemini native**
  - `NaruGeminiNativeStreamParser` consumes `streamGenerateContent?alt=sse` frames, feeds text
    parts/function calls, reads final `usageMetadata` (`promptTokenCount`,
    `candidatesTokenCount + thoughtsTokenCount` output normalization, `totalTokenCount`,
    `cachedContentTokenCount`, `thoughtsTokenCount`), leaves absent thinking at `-1`, and calls
    `pipeline.thinkingTokens(...)` once before finishing.
  - `NaruModelProtocolGeminiNative.chatStream` streams through the new parser; an overridable
    `streamChatPath`/`prepareStreamRequest` hook on `NaruModelProtocolBase` lets it post to
    `models/{model}:streamGenerateContent` with `alt=sse` while batch keeps `:generateContent`.
- **Tests** in `NaruThinkingWireTest`: Anthropic final usage with cache/thinking, Anthropic
  absent-thinking `-1`, Anthropic stream flag only when streaming, Gemini final usage with
  thinking/cache normalization, Gemini absent-thinking `-1`, plus existing batch/wire tests remain
  green. Pipeline token delivery is verified through the native thinking segment's token count.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl modules/llm-models/naru-llm-models-impl -Dtest=NaruThinkingWireTest test` | **21 tests, all green** |
| `mvn -o -B -ntp install` (full reactor, offline) | **BUILD SUCCESS** |
