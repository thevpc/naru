# Session rename API and web control — done

Completed on 2027-01-01.

- `POST /sessions/{id}/rename` accepts `{"name":"..."}` (or a plain-text name) and
  normalizes it through `NaruSessionNames.normalize`.
  - Live running sessions are renamed with `NaruSessionNameSource.USER` and saved when
    no turn is active.
  - Saved/idle sessions are updated in the workspace catalog.
  - Unknown sessions return 404; unsaved known-only sessions return 409 with guidance.
- The built-in web client adds a Rename button that prompts for the name and refreshes
  the session listing.
- `NaruAdaptersTest` now covers renaming in the saved history/delete flow and asserts the
  web page has the rename control.
