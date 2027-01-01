# Model-backed embedding provider for memory and RAG — done

Completed on 2027-01-01.

- Added `ModelEmbeddingProvider` implementing the semantic `EmbeddingProvider` SPI over
  a NARU provider's native `NaruEmbeddingProtocol` (`NaruEmbeddingRequest` /
  `NaruEmbeddingResponse`), with vector shape/finite-value validation.
- Added `EmbeddingProviders.forTask(task)` resolving `naru.memory.embedding`:
  - blank/`tfidf`/`local`/`default` → built-in TF-IDF;
  - `none`/`off`/`false` → disabled (still fails loudly);
  - any model key such as `openai/text-embedding-3-small`, `model:<key>`, or a
    registered model name → that provider's embedding protocol.
- `NaruMemoryStore.forTask` now uses the factory, so `memory_add`/`memory_search` and
  the `/memory` directive use real model embeddings when configured.
- Added `RagIndex.inMemoryForTask(task)` and extended `RagIndex.indexFile` to use the
  document extractor from the previous batch.
- `ModelEmbeddingProviderTest` (2) covers model-protocol calls through memory tools and
  RAG, plus clear failures for missing providers and disabled mode.
