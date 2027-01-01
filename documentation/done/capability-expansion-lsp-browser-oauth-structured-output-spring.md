# Capability expansion — persistent LSP, browser fallback, remote OAuth, structured output, Spring starter, worktrees — done

Completed on 2027-01-01. Scope: turn the practical capability gaps found by the
library/web/framework audit into usable features without cloning OpenCode's JS
plugin/config ecosystem.

## Persistent language-server support + LSP tools

- `LspDiagnostics` now keeps one persistent LSP process per session/root/command
  (reused across edits), with `didOpen`/`didChange` synchronization and diagnostics.
  A session extension (`LspSessionExtension`) closes processes when the session ends;
  a shutdown hook covers direct tool/library use.
- New model-facing tools in the `fs` toolset:
  - `lsp_diagnostics` — run diagnostics without editing;
  - `lsp_hover` — hover/type information;
  - `lsp_definition` — definition locations;
  - `lsp_references` — reference search;
  - `lsp_completions` — completion items with detail/insert text;
  - `lsp_code_actions` — list code actions;
  - `lsp_apply_code_action` — apply a code-action `WorkspaceEdit` or command, with
    write-permission checks on every target file.
- `LspToolsTest` covers all operations against a persistent fake stdio LSP server.

## Browser automation upgrades

- Added `browser_eval` (JavaScript evaluation; Chromium/CDP backend, tagged `write`).
- The HTTP/DOM fallback now produces real PNG screenshots via pure raster bitmap-text
  rendering (title, URL, wrapped page text) with no `Graphics2D`/AWT toolkit use, so
  screenshots work in headless library/web deployments without Chromium or an X display.
- `BrowserToolsTest` covers DOM fallback screenshot output and CDP evaluation.

## Remote MCP OAuth in web deployments

- Added `NaruOAuthCallbacks` (`net.thevpc.naru.api.server`) as a host bridge for
  authorization-code callbacks; `McpOAuth` now accepts non-loopback redirect URIs
  (e.g. a public web app callback) in addition to loopback listeners.
- `NaruHttpTurnServer` exposes `GET /oauth/callback` (unauthenticated OAuth redirect
  handler keyed by random state) and `GET /oauth/pending` (authenticated list of
  pending authorization URLs for a UI/operator). Tests cover both the MCP exchange
  with an external redirect URI and the HTTP callback route.

## Structured output

- New `NaruStructuredOutput` API in `naru-api`:
  - `parse(text, Class<T>)` / `fromElement(element, Class<T>)` for records, POJOs,
    nested objects, collections, maps, primitives, enums and `Optional`, tolerating
    JSON code fences and prose around the JSON;
  - `schema(Class<T>)` / `instructions(Class<T>)` JSON-schema generation;
  - `ask(provider/model/context, prompt, type)` and `ask(task, model, prompt, type)`
    one-call helpers.
- `NaruStructuredOutputTest` covers fenced parsing, nested records/lists/maps, POJOs,
  schema generation and scripted-provider `ask`.

## Spring Boot integration

- New `integrations/naru-spring-boot-starter` module (Boot 4.1.1):
  - `@AutoConfiguration` creates a `NaruWorkspace` bean rooted at
    `naru.project-dir`, applies `naru.model` and `naru.server.tags`;
  - optional `NaruHttpTurnServer` bean when `naru.server.enabled=true` with
    bind address, port, token and model properties;
  - Actuator `HealthIndicator` and `/actuator/naru` endpoint (workspace status,
    live/saved sessions, per-session details);
  - typed `NaruProperties`, auto-configuration imports and configuration metadata.
- `NaruSpringStarterTest` verifies workspace creation, started server, health UP and
  endpoint status.

## Isolated worktrees for parallel agents

- `/start --worktree` creates an isolated git worktree on branch
  `naru/<task>-<id>` under `.naru/local/worktrees/` and sets it as the child task's
  working directory (with shell EXECUTE permission check and `worktree.path` /
  `worktree.branch` task vars).
- New git tools: `git_worktree_add`, `git_worktree_list`, `git_worktree_remove`
  (list is read-only and plan-mode safe; add/remove carry `write`).
- `GitWorktreeToolsTest` covers creating, listing and removing a worktree.

## Scheduler concurrency hardening

- `NaruSchedulerImpl` now stores worker metadata in a `ConcurrentHashMap` and serializes
  worker creation/retirement bookkeeping, fixing a rare `NullPointerException` during
  concurrent session start/stop churn.

## Verification

- Targeted tests: `LspToolsTest`, `FilePostEditTasksTest`, `BrowserToolsTest`,
  `McpTransportSupportTest`, `NaruStructuredOutputTest`, `NaruSpringStarterTest`,
  `NaruAdaptersTest`, `LibraryWebParityTest`, `GitWorktreeToolsTest`, plan/tag/tool
  parity tests.
- Full reactor: `DISPLAY=:1 mvn -o -B -ntp install` (with a working X display for
  desktop UI tests) → **BUILD SUCCESS**.
- Desktop turn-host: `-Dnaru.desktop.host=turn test` → **439 tests, 0 failures**.
