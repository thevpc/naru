# Document text extraction and RAG ingestion — done

Completed on 2027-01-01.

## Added

- `DocumentTextExtractor` in `naru-semantic-impl`:
  - reads UTF-8 text/markdown/JSON/code-like files (rejects NUL-containing binaries);
  - converts HTML to plain text while dropping script/style content;
  - extracts PDF text with PDFBox (rejects encrypted PDFs and files over 50 MiB);
  - extracts DOCX, PPTX and XLSX directly from OOXML ZIP/XML parts without an Apache
    POI dependency, preserving paragraph/slide/row order and shared/inline strings.
- New `document_extract` tool (`fs` + `semantic` tags, read-only and plan-mode safe):
  - takes `path` and optional `max_chars` (default 50,000, max 200,000);
  - enforces FILE READ access policy and returns bounded output;
  - reports unsupported binary formats clearly.
- `RagIndex.indexFile` now uses the extractor, so PDF/DOCX/PPTX/XLSX documents can be
  indexed directly instead of failing on binary `readString()`.

## Tests

- `DocumentExtractToolTest` (2): direct extraction of text, HTML, DOCX, PPTX, XLSX and
  PDF; RAG indexing of a DOCX; tool truncation and READ permission denial.
- `NaruRagPipelineTest`, `NaruPlanModeToolGateTest`, `NaruToolParityRegressionTest` and
  `LibraryWebParityTest` remain green (plan allowlist includes `document_extract`).
