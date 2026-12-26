# T13 Docs and screenshots — done

Moved out of `todo/todo-thinking-control.md` on 2026-12-25.

## The question the item asked

> `documentation/thinking-control-mapping.md` is the reference. The desktop
> controls and `/thinking` output are not illustrated. Add a short user-guide
> section with the console output and the control's states, terminal transcripts
> for `/thinking`, `/thinking --policy=strict`, `/start --thinking=off` and
> `/model add --thinking-capability=...`, and a "how to add a model without a
> release" recipe pointing at `thinking-presets.tson`.

## Shipped

- Added `documentation/user-guide/content/thinking-control.md`:
  - portable setting grammar and console examples;
  - `/thinking` and `/thinking --policy=strict` transcripts captured from the
    actual directive output (source, capability with `asOf`, effective request,
    exactness, policy, allowed values);
  - `/start --thinking=off --explain` transcript showing
    `env=model.thinking="off" (flag)`;
  - `/model add ... --thinking-capability=...` and `/model show` transcripts
    matching the real output strings;
  - desktop `ThinkingControl` state table/description: source chip, stop labels
    (`default (on/off)`, `(approximate)`, `(coerced)`, `(ignored)`), per-axis
    exactness (`thinking: …` / `depth: …`), grouped native headers, depth
    disable rule for `scope=thinking`, and strict refusal behavior;
  - "Add a model without a release" recipe for
    `.naru/(local/)config/thinking-presets.tson` with a valid TSON example,
    glob/`asOf`/`wire` notes, invalid-row warning behavior, and the explicit
    registration precedence.
- Linked the new guide from `documentation/user-guide/README.md` and from the
  Console/UI section of `documentation/thinking-control-mapping.md`.
- Updated the mapping doc verification date to separate the llama.cpp probe
  (2026-12-25) from other provider rows (2026-12-06), and refreshed the
  streaming-usage note for OpenAI/Anthropic/Gemini reasoning counts.
- No screenshots contain a grammar-rejected value; the UI section documents the
  exact allowed labels/states textually.

## Gate

| Check | Result |
| --- | --- |
| Transcripts captured from a real `NaruSession` + directives | matches documented output |
| Full reactor `mvn -o -B -ntp install` (last code change: T5; T9/T13 are docs-only) | **BUILD SUCCESS** |
