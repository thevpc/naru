# Extension-declared model registration parameters — done

Completed on 2026-12-26. Closes **Track A** of
`documentation/plans/remaining-feature-closure.md` (the remaining Phase 3/5 work from the
typed-fields registration plan).

## What landed

- **Public API:** `NaruModelParamDeclaration` describes a provider-owned parameter with
  canonical key, label, description, value kind (`NaruRegistrationFields.Kind`), secret flag,
  aliases and suggested values. `NaruModelProvider.paramDeclarations()` is an additive default
  returning an empty list, so every existing provider compiles and behaves the same.
- **Registration pipeline:** declarations attach to a `NaruModelRegistration`, fold extras
  aliases onto canonical keys (canonical spelling wins), normalize declared kinds, mask declared
  secret literals in `masked()`/`toString`, and expose alias-aware `extra(...)`. The store
  consults the provider declarations for the public/private split, canonical origins and reads;
  `NaruSessionImpl` wires the lookup to the live registry.
- **Rules and `/model`:** `NaruModelRegistrationRules` attaches the provider's declarations and
  rejects unreadable declared kinds with a field-specific message. `/model add|update`
  completion merges core fields with the selected provider type's declarations (and infers them
  for an update of an existing registration); registered listings mask declared secrets.
- **Shipped declarations:**
  - `llamacpp`: `bin` (`binary`), `tmp` (`tmpDir`), plus `chatPath`, `probe`, `tools` declared
    for documentation even where core also owns the key;
  - `custom`: `embedding`, `cachingMode` (`cacheMode`);
  - `openrouter`: `httpReferer` (`referer`), `xTitle` (`title`);
  - `gemini`: `cacheTtl`.
- **Desktop Settings:** `ModelRegistrationGateway.paramDeclarations(type)` exposes the list to
  `ModelProvidersPane`. Declared parameters render as first-class form rows with the
  declaration label, typed widget, suggestions, owner badge and secret masking; they participate
  in the single-save change set and kind validation. Duplicate core declarations stay on their
  core rows, and undeclared extras remain in the raw table.
- **User guide:** `documentation/user-guide/content/model-registrations.md` §7 now carries the
  core descriptor table (groups, keys, kinds, aliases, flags) and the provider-declared table;
  §11 documents `paramDeclarations()`; §12 describes the generated desktop form.

## Verification

- `core/naru-api`: `NaruModelParamDeclarationTest` (6), `NaruModelRegistrationRulesTest` (21)
  green; covers empty defaults, canonicalization/aliases, kind normalization, secret masking,
  declared-field validation and the declaration lookup helper.
- `core/naru-impl`: `NaruRegistrationStoreTest` (9) green; covers declared secret literals going
  to the private file, canonical writes, alias folding on read and canonical origin lookups.
- `modules/llm/naru-llm-impl`: `NaruModelDirectiveRegistrationTest` (38) green; covers completion
  merging declarations in order, suggested values, alias folding through `/model add`, secret
  masking in `/model registered`, and invalid-kind refusal.
- `modules/llama-cpp/naru-llama-cpp-impl`: `NaruLlamaCppProviderDeclarationsTest` (2) green.
- `modules/llm-models/naru-llm-models-impl`: `NaruProviderDeclarationsTest` (3) green.
- `app/naru-desktop`: `ModelProvidersPaneTest` (22) green; covers declared form rows,
  labels/owners, masked secrets, undeclared-extras separation, one-save multi-field writes and
  invalid declared kinds.
- Full reactor install: **BUILD SUCCESS** under both default `InteractionHost` and
  `-Dnaru.desktop.host=turn` (`TurnApiHost`).
