# T7 settings: custom model providers and models — done

Moved out of `todo/todo-ui.md` on 2026-12-25.

## The question the todo asked

> Need a way to configure custom model providers and models

## Diagnosis

`ModelProvidersPane` already edits the project's and user's `registrations.tson` through
`ModelRegistrationGateway`: every declared field from `NaruRegistrationFields` is generated as a
typed input (provider, protocol, model, models, url, apiKey, context length, …), undeclared params
have their own table, and the hidden-provider/model list is the view-only axis. What was missing
was an explicit way to start a new registration: the id field tooltip mentioned typing a new id,
but the form remained filled from the selected row, so a user could easily edit the old endpoint
by accident.

## Shipped

- Added a `＋` button to the Models & providers form head with tooltip "Start a new registration
  (clear the form)".
- Clicking it clears the table selection, binds a blank registration into every field, clears the
  id field and focuses it, with a status hint to type an id and parameters and save with `✓`.
  Saving then calls the gateway with `update=false` (create) for the new id.
- Added `ModelProvidersPaneTest.thePlusButtonStartsANewRegistrationAndSaveCreatesIt`: verifies the
  old row's provider/model do not leak into the new form, and that saving with a fresh id produces
  one `save project create …` write containing the new provider and model.
- Updated the hidden-provider test to address the hide `＋` by tooltip so it does not confuse the
  two plus buttons.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl app/naru-desktop -Dtest=ModelProvidersPaneTest test` | **20 tests, all green** |
