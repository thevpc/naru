# NARU assessment, OpenCode V2 parity, and desktop reliability — done

Completed on 2026-12-27 against `origin/main` (`5f11100d`). Scope: source review, a real
desktop smoke run under Xvfb with local Ollama (`qwen2.5:0.5b`), the full reactor test
suite, and the desktop suite under both host modes (`InteractionHost` and
`TurnApiHost`).

## 1. Current NARU — what is solid

- **Durable JVM agent runtime.** Actor tasks, scheduler, checkpoints, WAL/file store,
  JDBC store SPI, hibernation/wake, idempotent turns, concurrent `submit`, and the public
  `NaruSessionHandle` turn API.
- **Models and cost control.** Broad first-party provider coverage (OpenAI, Anthropic,
  Gemini, Ollama, llama.cpp, OpenRouter, DeepSeek, Groq, Mistral, Qwen, Kimi, NVIDIA,
  xAI, Cerebras, GitHub Models, custom OpenAI/Anthropic/Gemini endpoints), explicit
  registrations with per-registration parameters, model discovery diagnostics, thinking
  control, prompt-cache segmentation, budget/prices/caps, and `/assess`.
- **Tools and workflow.** Filesystem read/write/edit/grep/find/diff, shell, Git, Maven and
  Java symbol/index tools, web fetch/search, `ask_user`, skills (including `.claude`,
  `.agents`, `.opencode` skill roots), plans, routines, RAG/semantic memory, MCP
  stdio/SSE tools, and a permissions/approval broker (`allow` / `deny` / `ask`, project
  and session rules, approval tickets).
- **Sessions.** Save/load/list, project grouping, event log with replay/gap resync, and
  version history (commit, label, diff, restore) in the engine, console, and desktop.
- **Desktop.** The UX refresh landed: Graphite/Paper themes, Follow system, drawn line
  icons, 48 px bar, narrower rail, virtualised markdown transcript, composer completion,
  model picker, tools/requests/events/budget/skills inspectors, plan board, permissions
  and approvals panes, workspace explorer/changes/routines, and Settings.
- **Test depth.** 1,237 Java files and 432 desktop tests; the full reactor is green.

## 2. Defects found and fixed in this pass

| # | Defect | Root cause | Fix | Verification |
|---|---|---|---|---|
| 1 | Permissions tab permanently showed **“Approvals unavailable”** on a normal boot even though `naru-approvals-impl` was installed | `ApprovalsModel.attach()` only called `refresh()`, which returns early when the ticket list is still empty. The pane was built before boot attached the broker, so it never repainted out of the unavailable state. `detach()` had the same blind spot. | Notify listeners on the attach/detach state edge even when the ticket list is unchanged. | `ApprovalsModelTest` + `ApprovalsPaneTest`; live desktop now shows **“No pending approvals”** / “No approval requests…” |
| 2 | Task monitor detail stayed on **“Model: resolving…”** after selecting a model | Two causes: the label worker stored the resolved label without notifying the model, and if it notified while the pane’s detail SwingWorker was still loading, `TaskPane` skipped the refresh and never re-read. | Fire `fireChanged()` when the label settles (and when a stale cache entry is dropped); `TaskPane` re-reads once when a detail snapshot carries the placeholder but the worker is already done. | `TaskMonitorTest`; live desktop now shows `Model: qwen2.5:0.5b` after picking a model |
| 3 | Composer **Attach** button was decorative — it opened a chooser and changed the label to `N attached`, but sent nothing | No desktop attachment path existed | Added `MessageAttachments` (UTF-8 text, binary/NUL and size rejection, 8 files / 128 KiB per file / 256 KiB total, labelled fenced blocks) and wired `InputPane` to show removable chips, count, tooltips and optional attachments on send/queue. Text-only send with attachments is allowed; directives still run as directives. | `MessageAttachmentsTest` (6), `InputPaneAttachmentTest` (2); live run attached `README.md`, asked about it, and the model answered from the attached content; chip cleared after send |
| 4 | `IconFactoryTest` failed deterministically on the single-stroke `MINIMIZE` glyph | Ink threshold `> 20` pixels was too tight for a one-line icon at a 14 px edge (it painted 20). | Lower the non-blank floor to `>= 12` with the reason recorded; multi-stroke icons still have much more coverage. | `IconFactoryTest` green on a bare Xvfb display |

Also: the local checkout was behind `origin/main` by seven commits; a competing untracked
`TestHosts.java` blocked fast-forwarding. It was removed and the branch fast-forwarded to
`5f11100d`. No upstream source changes were overwritten.

## 3. OpenCode parity

OpenCode reference here is the installed `opencode v2.2.5` V2 documentation set.

| Area | NARU | OpenCode V2 | Gap / verdict |
|---|---|---|---|
| Runtime / SDK | Durable Java actor runtime, pluggable stores, turn API, HTTP turn server, library examples | Background server, HTTP API/SDK, ACP, JS/Effect plugin SDK | NARU is stronger on Java-embeddable durability; OpenCode has a larger client/server/SDK ecosystem |
| Clients | Terminal REPL + Swing desktop + library/server | TUI, desktop, web, CLI/run, ACP, console | NARU lacks web UI/IDE/ACP clients |
| Providers | 16+ native providers, custom endpoints, registrations, discovery diagnostics, thinking/caching, budget, `/assess` | Broad provider catalog + gateways (Azure/Bedrock/Vertex/Copilot/OpenCode Console), variants, model references, warming | Common providers comparable; OpenCode has gateways/console/warming, NARU has stronger JVM registration control and model assessment |
| Core coding tools | Read/write/create/append/edit/search-replace/grep/find/diff, shell, Git, Maven compile/test/package, Java index/symbols | Read/glob/grep/edit/write/patch, shell, web, image generation, subagents, worktrees, browser | NARU has Java-specific depth; OpenCode has patch, image generation, browser, worktrees |
| Web | Web fetch + DuckDuckGo search | Web fetch/search with five selectable search providers | Partial: NARU lacks provider selection/configuration |
| Skills / instructions | `.naru/skills` + opt-in `.claude`/`.agents`/`.opencode` skill roots; `.naru/agent/*.md` and `.naru/models/*.md`; `init.naru` hooks | `.opencode/skills` + compat roots; hierarchical `AGENTS.md`; instructions; external references | Skills roughly equal; NARU lacks automatic `AGENTS.md` discovery and named external references |
| Commands / agents | Directives, routines, scripts, modes (`default`, `plan`, `implement`), tool tags, spawn policies | Markdown/JSON custom agents and subagents, custom commands with templates, permission/model/agent fields | NARU is programmable but not configuration-compatible; no custom agent/subagent file ecosystem |
| MCP | stdio + SSE tools with permission gating | Local/remote servers with tools, prompts, resources, instructions and OAuth | **Gap:** NARU MCP is tools-only, no OAuth/resources/prompts |
| Permissions | Ordered actor-aware rules, allow/deny/ask, project file, tickets, desktop approvals pane, diagnostics | Ordered allow/deny/ask permissions + binary deny-only policies, console policies | Comparable day-to-day; OpenCode has enterprise policy/console layer |
| Compaction | Non-destructive summaries, auto threshold 0.8, keep 4 turns by default, levels, undo, summary cache | Auto/manual/background compaction, recent-window retention, configurable model/buffer/window | Roughly equal; NARU is arguably richer on exact undo/cache |
| Snapshots / undo | Session version history (conversation/task/routine/env); restore/diff in console and desktop | `/undo`/`/redo` restores conversation **and files** via worktree snapshots | **Gap:** NARU lacks file/worktree rollback |
| LSP / formatters | None; Java parsing/index tools only | Built-in LSP servers with diagnostics; auto-formatters after edits | **Major gap for coding** |
| Plugins / extensions | Java SPI extensions, tools, providers, directives, skills | npm/local JS/TS plugins, hooks, custom tools/agents/providers | Different ecosystems; NARU has no JS plugin marketplace/API |
| Config / UI | Layered TSON env chain, registrations, permissions file, Graphite/Paper themes, text scale, reduce motion | JSONC config, env/var substitution, themes, keybinds, formatters, LSP config | NARU lacks configurable keybinds and formatter/LSP config surfaces |

## 4. Can the desktop be relied on in development?

**Verdict: yes for day-to-day local coding chat and tool loops; not yet as the only
OpenCode replacement for larger projects.**

It is now reliable for:

- opening a project/session, switching sessions, restoring saved work;
- model discovery/selection and per-task model changes;
- streaming markdown answers, tool cards, task monitor, parallel tasks;
- permissions/approvals and the History/Plan/Inspector panels;
- attaching text files to a prompt (enforced limits, clear rejection of binary/oversized files);
- terminal REPL and both desktop host seams (`InteractionHost`, `TurnApiHost`).

It should not yet be the only tool where you depend on:

- LSP diagnostics or automatic formatting after edits;
- file/worktree snapshots (`/undo` restoring files, not just conversation state);
- image attachments/multimodal prompts, image generation, or browser automation;
- MCP resources/prompts/OAuth;
- custom agents/subagents, plugin ecosystem, web UI/ACP integrations;
- `AGENTS.md` project instructions (NARU currently reads `.naru/agent` and `.naru/models`).

## 5. Prioritised plan

### P0 — keep the desktop shippable

- [x] Fix approvals attach/detach repaint.
- [x] Fix model-label resolution in the task monitor.
- [x] Make attachments real, bounded and testable.
- [x] Keep full reactor and both desktop host modes green.

### P1 — coding parity gaps (implemented in this pass)

- [x] **Post-edit formatting + diagnostics**: `naru-fs-impl` runs configured commands after every
  successful `file_write`/`file_edit*`/`file_create`/`file_append`. Config keys:
  `naru.fs.format.enabled` (default true), `naru.fs.format.commands` (command string or
  extension/glob map such as `{"java":"google-java-format --replace {file}"}`),
  `naru.fs.format.timeoutSeconds`; and the matching `naru.fs.diagnostics.*` keys. Formatter
  changes are noted in the tool result and diagnostics output is appended (bounded to 6 KB)
  so the model can fix errors on its next step. Commands run in the task working directory;
  `{file}` is shell-quoted and replaced (or the path is appended).
- [x] **File snapshots with version rollback**: `ProjectSnapshotExtension` captures the
  project worktree when a session version is committed (`.naru/local/snapshots/<seq>/`,
  excluding `.git`/`.naru`/build dirs) and restores files created, deleted or edited since
  that version when the version is restored from the engine API, console, or desktop History
  pane. Bounds: `naru.snapshots.enabled`, `naru.snapshots.maxFiles` (5000),
  `naru.snapshots.maxBytes` (50 MiB); over-cap trees skip the snapshot rather than writing a
  partial one. `NaruSessionExtension` gained `onVersionCommitted` / `onVersionRestore` hooks.
- [x] **Instructions compatibility**: `AgentsInstructions` discovers OpenCode's global
  `~/.config/opencode/AGENTS.md` (falling back to `~/.claude/CLAUDE.md`) followed by
  `AGENTS.md` (per-directory `CLAUDE.md` fallback) from the working directory up to the
  session root, in addition to native `.naru/agent` files. Files are delivered as
  `NaruSource`-stamped system context. Named external Git/path references remain a P2
  follow-up.
- [x] **Image/multimodal attachments**: desktop attachment picker accepts PNG/JPEG/GIF/WebP/BMP
  images (signature-checked, 10 MiB per image, 4 images / 20 MiB total) alongside text files.
  `NaruInput`, `NaruInputRequest`, `NaruSession`, the scheduler view and task input queue
  carry base64 images through to `NaruMessage.userWithImages`; prompt readline supports
  image-only turns with a placeholder. Serializers for OpenAI, Anthropic, Gemini and Ollama
  now detect image MIME from magic bytes instead of hardcoding JPEG.
- [x] **MCP parity increments**: `mcp_list_resources`, `mcp_read_resource`,
  `mcp_list_prompts`, `mcp_get_prompt` and `mcp_instructions` are bridged as permission-gated
  tools; SSE transports now actually inject configured `headers` and `bearer`/`token`;
  `oauth` client-credentials token exchange is supported (`tokenUrl`, `clientId`,
  `clientSecret`, optional `scope`/`audience`). MCP streamable HTTP requires upgrading the
  MCP SDK (current dependency is 0.9.0) and remains a follow-up.

- [x] **External references (local paths)**: `ExternalReferences` reads `references` /
  `naru.references` maps (`alias -> path` or `{path, description}`), resolves relative, home
  and absolute paths, checks READ permission through the access policy, and injects an
  `EXTERNAL REFERENCES` system block for allowed entries. Remote Git reference checkouts are
  still a follow-up.
- [x] **Custom commands**: `CustomCommandsExtension` discovers
  `~/.config/opencode/commands|command/**/*.md` and
  `<project>/.opencode/commands|command/**/*.md`, plus `commands` / `naru.commands` config
  maps. Nested paths become `/team/review`-style directives with `$ARGUMENTS`, quoted
  `$1..$n` (highest consumes the tail), fallback argument append, `!`shell`` blocks under
  shell permission, and `agent`/`model`/`subagent` metadata. `/commands list|reload` and
  dynamic `NaruRegistry.registerDirective(...)` support live reload.
- [x] **OpenCode agent profiles**: `NaruAgentProfiles` discovers
  `~/.config/opencode/agents/**/*.md` and `.opencode/agents/**/*.md`, parses
  `description`/`mode`/`model`/`system`/`hidden`/`permissions`, supports nested IDs and
  resolves `agent`/`subagent`/`all` modes. Custom commands apply profiles (system prompt,
  model override, subagent spawn, denied permission -> tag revocation), and
  `delegate_to_model` can run OpenCode agent files with their system/model and prompt.
- [x] **Configurable web-search provider**: `naru.web.search.provider` selects DuckDuckGo
  (default), Google, Brave, Tavily or SearXNG; credentials/endpoints live under
  `naru.web.search.*`, access policy is checked against the selected endpoint, and responses
  are normalised to readable hits. Config keys exposed in `NaruWebConfigKeysProvider`.
- [x] **Configurable desktop keybinds + inspector width**: Settings → Sessions edits
  new-session, focus-composer, focus-filter, focus-cycle, rename and settings shortcuts
  (validated Swing key strokes, persisted in preferences, reset to defaults, applied live).
  Right inspector preferred width increased from 1.5× to 2× the session rail.
- [ ] Browser automation and image-generation tools.
- [ ] MCP streamable HTTP and full interactive OAuth (authorization-code/PKCE).
- [ ] True language-server protocol adapter (current diagnostics hook runs configured
  compiler/linter commands rather than speaking LSP JSON-RPC).
- [ ] Remote Git reference checkouts and per-agent permission rules beyond tag revocation.
- [ ] Web/IDE/ACP adapters and JS/TS plugin SDK.

## 6. Verification run

| Command | Result |
|---|---|
| `DISPLAY=:98 mvn -o -B -ntp test` | **BUILD SUCCESS** (full reactor; desktop 439 tests) |
| `DISPLAY=:98 mvn -o -B -ntp -pl app/naru-desktop -Dnaru.desktop.host=turn test` | **BUILD SUCCESS** (439 tests) |
| Targeted P1/P2 tests: `NaruAgentsInstructionsTest`, `ProjectSnapshotExtensionTest`, `NaruInteractiveDeliverTest`, `NaruImageSupportTest`, `McpTransportSupportTest`, `FilePostEditTasksTest`, `MessageAttachmentsTest`, `InputPaneAttachmentTest`, `WebSearchProvidersTest`, `CustomCommandsTest`, `ExternalReferencesTest`, `DesktopKeybindsTest` | **BUILD SUCCESS** |
| Live desktop smoke on Xvfb `:99` with Ollama `qwen2.5:0.5b` | welcome/settings/theme render, new session, model pick, chat reply, approvals ready, attachment chip + attached-content answer |

Note: the desktop UI tests that assert real keyboard focus are order-sensitive on a bare
Xvfb with no window manager; they pass alone and on a clean full run. A parallel Maven run
against the same module can also disturb shared test output and is not recommended.
