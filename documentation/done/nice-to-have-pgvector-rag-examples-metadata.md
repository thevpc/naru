# Nice-to-have: pgvector, first-party RAG, examples, model metadata — done

Completed on 2026-12-26.

## pgvector integration

- `PgVectorStore` (in `naru-semantic-impl`, package `...semantic.pgvector`) is a
  dependency-free JDBC adapter for PostgreSQL + pgvector:
  - `init()` creates the `vector` extension, table with `vector(dimension)` column and
    HNSW cosine index (`vector_cosine_ops`);
  - `upsert`, `delete`, `deleteByMetadata`, `clear`, `size` and `search` use standard
    JDBC and `::vector`/`::jsonb` casts, with validated table/column names;
  - floating-point vector literal formatting rejects wrong dimensions and non-finite values.
- `PgVectorRagStore` adapts it to the RAG `RagVectorStore` SPI.

## First-party RAG pipeline

- `RagIndex` in `...semantic.rag`: overlapping boundary-aware chunking, embedding through
  the embedding `EmbeddingProvider` SPI, replace-by-document indexing, cited context
  formatting (`[n] source (chunk, score)`), and `augment(...)` producing ready system/user
  `NaruMessage`s plus `RagPrompt` citations.
- Stores: default `InMemoryRagVectorStore` and PostgreSQL `PgVectorRagStore`.

## End-to-end examples

- `Ex05ApplicationStore`: application-owned `NaruSessionStore` (subclass with its own
  storage root, history save counter, and session builder `.store(...)`) showing a durable
  turn and the resulting session file.
- `Ex06BackendTurns`: backend turn handling with ordered listener events, idempotent retry
  returning the original outcome without a second model call, and a following hibernated
  turn.
- Both run offline with the scripted model and are listed in `examples/library/README.md`.

## Model capability metadata review

- Tuned per-model context metadata where stale:
  - OpenAI: GPT-4.1 1M, GPT-5 400K, O-series 200K, embeddings 8191;
  - DeepSeek current chat/reasoner 128K; Kimi default 128K (K2 256K); Qwen default 128K,
    turbo/longcontext 1M;
  - Gemini 1.5 Pro 2M, current 2.x Pro/Flash 1M, embeddings 2K;
  - GitHub Models GPT-4.1 1M, O-series 200K, Phi-4 16K;
  - cleaned dead/stale Cerebras branch and comments.
- `NaruModelCapabilityMetadataTest` pins the tuned families.

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl modules/semantic/naru-semantic-impl test` | **5 tests, green** |
| `mvn -o -B -ntp -pl modules/llm-models/naru-llm-models-impl test` | **281 tests, green** |
| `Ex05ApplicationStore` / `Ex06BackendTurns` offline runs | **pass** |
