# Automatic formatter discovery — done

Completed on 2027-01-01.

- Added `FormatAutoDiscovery` fallback when no explicit `naru.fs.format.commands`
  mapping matches an edited file:
  - Java `google-java-format --replace`, Kotlin `ktlint -F`, Python `black`/`ruff format`,
    Go `gofmt -w`, Rust `rustfmt`, C/C++ `clang-format -i`, JS/TS/JSON/CSS/HTML/Markdown/YAML
    `prettier --write`, Shell `shfmt -w`.
  - Resolves absolute executable paths from PATH or optional
    `naru.fs.format.auto.path` directories.
  - Explicit formatter configurations always win; `naru.fs.format.auto=false` disables
    auto-formatting.
  - Declared `naru.fs.format.auto` and `naru.fs.format.auto.path` in
    `NaruFsConfigKeysProvider`.
- `FormatAutoDiscoveryTest` covers auto-formatting through `FileToolHelper.fileWrite`
  and the disable switch.
