# T6 workspace environment — add a config parameter — done

Moved out of `todo/todo-ui.md` on 2026-12-25.

## The question the todo asked

> there is no trivial way to "add" a new config param (perhaps a new button right with other
> remove etc...)

## Diagnosis

`WorkspaceEnvPane` already had the key/value editor, the private/public scope radios, a save (`✓`),
a remove (`×`) and a refresh (`⟳`) button, and it wrote through the same `/settings` catalog and
value typing. But there was no explicit new-entry action: adding a key meant retyping over the
fields of the currently selected row, which was easy to mistake for editing that row.

## Shipped

- Added a `＋` button beside `✓`/`×`/`⟳` in `WorkspaceEnvPane` with tooltip "Start a new config
  key (clear the fields)".
- Clicking it clears the key and value fields, clears the table selection, resets the value
  vocabulary/tooltip, and focuses the key field with a hint to type a value and save with `✓`.
  The private/public choice is left as the reader set it.
- Added `WorkspaceEnvPaneTest`: it seeds an existing key, selects its row, clicks the new-entry
  button and verifies both fields are empty, then saves a second key and verifies the new key
  landed in the private `env.tson` while the old key stayed intact.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl app/naru-desktop -Dtest=WorkspaceEnvPaneTest test` | **1 test, all green** |
