# Desktop directive parity audit — done

Completed on 2026-12-26. Closes the directive-parity part of Phase 6: every directive exposed by
the engine is classified as **panel-ised**, **rendered** (the generic composer/statement path shows
its result in a directive-result card), or **deliberately unchanged** (script-only/control-flow or
terminal-host concern). The composer intentionally does not hard-code the list: it asks the engine
whether a line is a directive (`NaruSessionModel.isDirective`) and runs it through
`NaruTask.invokeDirective`, so every registered directive works and any future one appears without
a desktop change.

Two host-parity defects found by the audit were fixed:

- `/exit` was caught as an ordinary directive failure by the desktop. `NaruSessionModel` now
  catches the engine's `NCancelException` as a normal exit request, invokes an EDT exit handler
  wired by `MainWindow` to `WINDOW_CLOSING`, and reports no error.
- `/buffer` switched the engine input mode but the desktop never showed or synced it.
  `NaruSessionModel` now tracks the foreground task's `NaruInputMode` (`LINE`/`BLOC`) on its task
  refresh, and the composer has a `LINE`/`BLOC` indicator with tooltip near the mode/thinking
  controls.

## Classification

`HELP.md` currently lists 39 directive names plus the `goto`/`return` control-flow statements; the
tree also registers six directives added after that file was generated (`help`, `approval`,
`thinking`, `assess`, `compact`, `memory`).

| Directive | Desktop classification |
| --- | --- |
| `/assert` | Rendered directive result; script control values visible in task detail |
| `/budget` | **Panel:** Inspect → Budget; label/price/grouping operations rendered in composer |
| `/buffer` | **Indicator:** composer LINE/BLOC label; engine directive toggles it |
| `/cat` | **Panel:** Workspace → Explorer file preview; also rendered in composer |
| `/cd` | Rendered; reflected in Inspector Context working directory |
| `/context` | **Panel:** Inspect → Context; full output also rendered |
| `/exit` | **Host action:** closes the desktop window (deliberate terminal equivalent) |
| `/file` | Rendered; filesystem changes visible through Workspace Explorer/Changes |
| `/fire` | Rendered; event delivery visible in Inspect → Events |
| `/go` | Rendered; runs a model turn in the conversation |
| `/goto` | Script control-flow statement; deliberately no panel |
| `/help` | Rendered; composer completion lists registered directives |
| `/history` | Rendered; transcript history/window controls cover reading/paging |
| `/llamacpp` | Rendered; provider/model management in Settings → Models & providers covers the common path; server lifecycle stays composer-driven |
| `/ls` | **Panel:** Workspace → Explorer; also rendered |
| `/memory` | Rendered semantic-memory result (extension-owned; deliberately no built-in panel) |
| `/mode` | **Control:** composer mode selector; direct command rendered |
| `/model` | **Panel/control:** composer model picker + Settings → Models & providers; registration/toggle commands rendered |
| `/ollama` | Rendered; Settings → Models & providers handles model/provider selection; install/server commands stay composer-driven |
| `/on` | Rendered; hook events appear in Inspect → Events |
| `/permission` | **Panel:** Permissions tab (rules/default/reload/save); check/explain rendered |
| `/plan` | **Panel:** Plan tab; activation/deactivation/edits write through the same service |
| `/print` | Rendered directive output |
| `/project` | **Panel:** session rail groups + group forms; direct commands rendered |
| `/pwd` | Rendered; Inspector Context displays working directory |
| `/return` | Script control-flow statement; deliberately no panel |
| `/routine` | **Panel:** Workspace → Routines; direct commands rendered |
| `/session` | **Panel:** session rail + History tab; list/load/save/restore/versions/commit/label/diff rendered |
| `/sessiondir` | Rendered; selected task/detail and workspace root reflect the change |
| `/set` | Rendered; variables visible in Inspector Context/task frames |
| `/settings` | **Panel:** Settings surface; direct key/value commands rendered |
| `/sh` | Rendered shell result (permission-gated like the terminal) |
| `/skills` | **Panel:** Inspect → Skills; management commands rendered |
| `/sleep` | Rendered; waiting task/state visible in task monitor |
| `/source` | **Panel:** Workspace → Routines; inline execution rendered |
| `/spawn-policy` | Rendered; policy application visible in spawned task tree |
| `/start` | **Panel:** task rail/monitor; spawn output rendered |
| `/system` | Rendered system-command result |
| `/tags` | **Panel:** Workspace → Tools & tags + composer tag strip |
| `/task` | **Panel:** task rail/monitor and detail; list/frames/kill/hold rendered |
| `/thinking` | **Control:** composer ThinkingControl; direct commands rendered |
| `/tools` | **Panel:** Workspace → Tools & tags + Tools inspector |
| `/use` | **Panel:** Workspace → Routines; direct command rendered |
| `/wait` | Rendered; waiting/blocked state visible in task monitor |
| `/approval` | **Panel:** Permissions → Approvals; list/approve/deny rendered in console and desktop |
| `/assess` | Rendered assessment output (deliberately no dedicated desktop report panel) |
| `/compact` | Rendered preview/status/undo output; compacted context visible in Inspect → Context/Requests |
| `/help` | Rendered help text; composer completion covers command discovery |

## Tests

| Command | Result |
| --- | --- |
| `DISPLAY=:3 mvn -o -B -ntp -pl app/naru-desktop -am -Dtest=DirectiveHostParityTest -Dsurefire.failIfNoSpecifiedTests=false test` | **1 test, green** (real booted model: `/buffer on/off` updates model mode; `/exit` invokes host exit handler once with no failure) |
| `DISPLAY=:3 mvn -o -B -ntp install` | **BUILD SUCCESS** (full reactor; run after the directive parity changes) |

The alternate `TurnApiHost` host and the shared widget-suite run over both hosts are complete in
[`turn-api-host-adapter.md`](turn-api-host-adapter.md).
