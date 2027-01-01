# Unified diff patch tool — done

Completed on 2027-01-01.

## Added

- `file_apply_patch` in the `fs` toolset (`FilePatchTool`):
  - applies unified diff patches to one or more UTF-8 text files;
  - supports `---`/`+++` headers, `a/`/`b/` Git prefixes, multiple hunks per file,
    multiple files, creation and deletion via `/dev/null`, and
    `\ No newline at end of file` markers;
  - accepts a headerless single-file patch when `path` is provided, or a `path`
    override for a single-file patch;
  - validates every file and hunk before writing, so a context/deletion mismatch leaves
    all files unchanged;
  - checks `NaruFsGuard` WRITE permission on every target;
  - runs configured post-edit formatter/diagnostics hooks through
    `FilePostEditTasks.afterWrite`;
  - supports `dry=true` to validate and summarize without writing.
- The tool wears `fs` + `write`, so plan mode continues to exclude it automatically.

## Tests

- `FilePatchToolTest` (5): multi-file modify/create/delete, headerless patch + dry-run,
  atomic failure across files, permission denial, and no-trailing-newline handling.
- `NaruToolParityRegressionTest` and `NaruPlanModeToolGateTest` remain green.
