# Automatic language-server discovery — done

Completed on 2027-01-01.

- Added `LspAutoDiscovery` for post-edit diagnostics and model-facing `lsp_*` tools:
  - when no explicit `naru.fs.lsp.commands` / `naru.fs.lsp.servers` mapping applies, checks
    for installed language-server executables on PATH (and optional `naru.fs.lsp.auto.path`
    directories);
  - supported defaults: `jdtls` (Java), `kotlin-language-server`, `pyright-langserver
    --stdio`/`pylsp` (Python), `gopls` (Go), `rust-analyzer`, `clangd` (C/C++),
    `omnisharp -lsp` (C#), `typescript-language-server --stdio` (JS/TS), JSON/YAML/Shell/
    Markdown servers;
  - explicit `naru.fs.lsp.auto=false` disables auto-detection; explicit configurations
    always take precedence.
  - discovered executables are returned as absolute paths so non-PATH search directories
    work for spawned processes.
- Declared `naru.fs.lsp.auto` and `naru.fs.lsp.auto.path` in `NaruFsConfigKeysProvider`.
- `LspAutoDiscoveryTest` covers detection, disabled mode, unknown extension, and real
  diagnostics output through an auto-discovered fake `jdtls` server.
