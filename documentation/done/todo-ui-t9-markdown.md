# T9 Markdown in the conversation transcript — done

Moved out of `todo/todo-ui.md` on 2026-12-25.

## The question the todo asked

> the pasted Javadoc/Markdown snippet is displayed verbatim, must support markdown in the
> conversation transcript, this must include the case of "streaming" aka all the text is not
> provided as one and should be implemented in the most efficient manner

## Diagnosis

Two gaps in the desktop renderer:

1. `BlockStyle` marked only `AGENT_RESPONSE` as `markdown = true`; live and restored model answers
   use `MODEL_RESPONSE`, so `MarkdownRenderer` rendered them through `TextHtml.codeBlock` — plain
   monospace with literal `##`, `**` and fences.
2. `MarkdownRenderer` refused open blocks entirely, so even after enabling Markdown for
   `MODEL_RESPONSE`, a streaming answer stayed plain text until the turn closed and the durable
   message arrived.

## Shipped

- `BlockStyle`: `MODEL_RESPONSE` is now a Markdown mode (`markdown = true`), alongside
  `AGENT_RESPONSE`; `SCRIPT`, tool cards, thinking and raw log modes remain plain/fixed-width.
- `TranscriptBlock.htmlCoversText()`: returns true when cached HTML was rendered from the block's
  current text, including while the block is open. `htmlIsCurrent()` still means the block is
  closed and the cache is final.
- `MarkdownRenderer`:
  - snapshots `(block, text, length)` on the caller thread instead of reading mutable text from
    the worker;
  - `requestStreaming(block)` renders open Markdown blocks from the latest snapshot, coalescing by
    block id so a fast token stream never queues one job per token;
  - the worker publishes HTML only when the snapshot still matches the block's length, then
    schedules one follow-up pass if more tokens arrived while it rendered;
  - closed-block rendering and its one-shot cache path are unchanged.
- `TranscriptPane` requests streaming Markdown for visible open Markdown blocks on render and
  after each text refresh; `shownHtml`/`ChatMessageCard` use `htmlCoversText()` so the rendered
  snapshot is painted in place.
- Tests:
  - `MarkdownRendererTest`: `MODEL_RESPONSE` is Markdown; a streaming block renders partial
    Markdown while open, updates in place as text grows, and settles on close without claiming
    final currency early.
  - `TranscriptPaneStreamTest`: a live `MODEL_RESPONSE` heading/bold/fenced-code stream shows
    rendered HTML while still open (no `##` or fence markers in the card), and the block still
    holds the raw Markdown source.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl app/naru-desktop -Dtest=MarkdownRendererTest,MarkdownHtmlTest,TranscriptPaneStreamTest,TranscriptModelTest test` | **43 tests, all green** |
| `mvn -o -B -ntp -pl app/naru-desktop test` | **358 tests, 0 failures, 0 errors** |
| `mvn -o -B -ntp install` (full reactor, offline) | **BUILD SUCCESS** |
