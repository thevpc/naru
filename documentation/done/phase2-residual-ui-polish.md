# Phase 2 residual UI polish — done

Completed on 2026-12-26. Closed the remaining actionable UI notes from the Phase 2 open list
that did not require an owner design decision.

## Fixes

- **Welcome card duplicate New Session.** The card now hides its generic **＋ New Session**
  button whenever the session rail already has a group-row plus that files the new session under
  that group. A bare workspace with no group rows keeps the welcome button as its only door. The
  door state refreshes after the session list rebuilds, so a catalog/project load arriving after
  the welcome page still updates it.
- **Completion card clipped in short windows.** `CompletionPopup` now caps its layered card
  height to the available layered-pane height (leaving a small margin) while keeping at least one
  row; the card's inner `JScrollPane` scrolls the remaining candidates instead of the card
  extending past the pane edge and being clipped.
- **Permissions rows cut at the narrow rail width.** Permission list rows now use two compact
  lines: `PermissionsText.rowHead` carries sequence/id, effect and source; `rowDetail` carries
  actor kind, actions, resource type, patterns and subjects. The existing one-line
  `PermissionsText.describe` stays unchanged for tests/callers.
- **Stale Phase 2 notes confirmed resolved.** The Conversation tab opens unfiltered
  (`setTaskFilter(Long.MIN_VALUE)`), the transcript cards force viewport width wrapping, and the
  permission/approval jump targets are real panes rather than stubs.

## Tests

| Command | Result |
| --- | --- |
| `DISPLAY=:3 mvn -o -B -ntp -pl app/naru-desktop -Dtest=ComposerAreaTest,PermissionsPaneTest,PermissionsTextTest test` | **24 tests, green** (`ComposerAreaTest` 16, `PermissionsPaneTest` 2, `PermissionsTextTest` 6) |
| `DISPLAY=:3 mvn -o -B -ntp install` | **BUILD SUCCESS** (full reactor; run after the polish changes) |

Coverage added: short-window completion bounds inside the layered pane, renderer output for the
two-line permission row, and unit checks for the row head/detail split.
