# N4 Retrieval and long-term memory — done

Moved out of `todo/todo-next-features.md` on 2026-12-26.

## Shipped

- New persistent `NaruMemoryStore` in `naru-semantic-impl`:
  - entries persisted under `<project>/.naru/local/memory/<scope>.tson` (project
    or session scope; session scope filename includes session UUID);
  - default TF-IDF embedding provider (`TfIdfEmbeddingProvider`) with cosine
    similarity; explicitly disabled provider fails with a clear
    `no embedding provider configured` error instead of returning empty;
  - `add` replaces an existing entry with the same source (re-index/update),
    otherwise allocates a stable id; `search` returns `MemoryMatch` with entry,
    scope, score; supports session-only or session+project search; `list`/`clear`.
- New tools in the semantic toolset: `memory_add` and `memory_search` (cited
  results include score, scope, id, source, timestamp, text).
- New `/memory add <text> [--source=...] [--session]`,
  `/memory search <query> [--top=N] [--session|--all]`,
  `/memory list [--session]`, `/memory clear [--session]` directive provider
  registered through SPI.

## Tests

`NaruMemoryStoreTest` (3 tests):
- persistence across new store instances, source replacement, session/project
  isolation, combined search, clear;
- disabled/null embedding provider throws an explicit error for add and search;
- tools add a memory note and return cited search output.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl modules/semantic/naru-semantic-impl -Dtest=NaruMemoryStoreTest test` | **3 tests, green** |
