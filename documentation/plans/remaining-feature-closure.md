# Remaining feature closure plan

Status: **completed** · Created 2026-12-26 · Closed 2026-12-26

This plan tracks the remaining post-v1 features and verification work after the original
`README.md` TODO checklist and the desktop Phases 0–6 completed. Each track can ship
independently; keep the build green and move completion reports to `documentation/done/` when a
track closes.

Out of scope here: historical refactors already landed under `documentation/done/`, and any
changes that alter agent behavior without an explicit requirement.

---

## Track A — extension-declared model registration parameters (completed 2026-12-26)

Source: `documentation/plans/model-registration-typed-fields.md` Phase 3/5
(`paramDeclarations()`), plus the remaining provider-specific extras in the model
registration form.
**Closed:** declaration API, pipeline/store/CLI/desktop consumption, provider declarations,
tests and user-guide tables landed; see `documentation/done/extension-declared-registration-parameters.md`.

### Requirements

1. Add an additive provider SPI method on `NaruModelProvider`:
   `default List<NaruModelParamDeclaration> paramDeclarations()` returning an empty list so
   every existing provider remains source- and behavior-compatible.
2. Define `NaruModelParamDeclaration` in the public model API with the information a host and
   the registration store need:
   - canonical key, label/description, value kind (reuse `NaruRegistrationFields.Kind` or a
     dedicated equivalent), secret flag, aliases, and suggested values.
3. Consume the provider declarations in the registration pipeline:
   - the private/public file split and `NaruModelRegistration` masking must treat declared
     secret custom parameters as secrets;
   - the legacy `extras` name-match fallback must only exist where a declared field requires
     it;
   - `/model add|update` completion must merge core fields with the selected provider type's
     declarations instead of guessing names.
4. Declare llama.cpp knobs (`bin`, `tmp`, `chatPath`, `probe`, `tools`) rather than letting the
   core infer them by name. Any other extension provider carrying custom params must declare
   them too.
5. Desktop `ModelProvidersPane` must present declared extras with their labels/scope in the
   parameter form instead of only the raw `(undeclared parameters)` table; undeclared extras
   remain round-trippable.
6. Rewrite `documentation/user-guide/content/model-registrations.md` parameter tables from
   the descriptor/declaration vocabulary so docs and code cannot drift.

### Acceptance

- Core tests: default declarations are empty; aliases resolve canonically; declared secrets
  are masked in display/detail output and stay in private storage; a declared provider field
  completes and validates through `/model`.
- Llama.cpp tests prove its custom knobs are declared and no longer produced by name guessing.
- Desktop tests prove declared provider extras render in the form and undeclared extras still
  round-trip.
- Full reactor green under both host modes.

---

## Track B — desktop UX refresh closure (completed 2026-12-26)

Source: `documentation/plans/desktop-ux-refresh.md` (§12 decisions and Phases 0–4).
**Closed:** decisions recorded, tokens/theme, chrome/rail, transcript/composer, settings/dialogs
and accessibility/hygiene pass landed; see `documentation/done/desktop-ux-refresh.md`.

### Gate B0 — decisions

Resolve the six open design decisions recorded there (visual direction Graphite/Paper/Native,
accent hue, default theme behavior, icon approach, rail width, transcript measure). Record the
chosen values in that plan before changing pixels.

### Requirements

1. **Tokens and theme foundation:** central palette tokens, light/dark themes, hot-swap
   refresh for custom-painted components, contrast verification.
2. **Chrome and session rail:** title/status hierarchy, session grouping and hover/focus states,
   keyboard-accessible controls and focus order, predictable Chinese-whistle-free visuals.
3. **Transcript and composer:** card hierarchy, tool-output restraint, composer affordances,
   focus/hover feedback, markdown streaming rules unchanged.
4. **Panels, settings, dialogs:** consistent density, scroll/wrap behavior, accessible labels,
   dialogs with keyboard-safe escape/submit paths.
5. **Polish and accessibility:** replace remaining emoji/text glyphs where the chosen icon
   approach requires, verify contrast/focus/status not colour-only, capture Xvfb screenshots
   for the changed surfaces.

### Acceptance

- Decisions from Gate B0 are recorded and implemented consistently across light/dark themes.
- Existing desktop regression tests plus the host-mode suite pass (`InteractionHost` and
  `TurnApiHost`).
- New visual-geometry/accessibility tests cover changed custom components.
- The desktop retains all current behavior (no agent/session semantics changes) and the
  terminal REPL remains unaffected.

---

## Track C — external provider live verification (completed 2026-12-26)

Source: `documentation/thinking-control-mapping.md` rows marked **unverified**.
**Closed:** all 36 rows audited; verified rows retain dated evidence and unverified rows retain
explicit blocker notes; see `documentation/done/external-provider-live-verification.md`.

### Requirements

1. For each unverified provider family with available credentials, run live thinking/control
   checks and record:
   - provider/model id tested,
   - date of verification,
   - source documentation URL,
   - exact request setting and observed result.
2. Update `thinking-control-mapping.md` from **unverified** to the measured status/date only
   when a live check actually ran.
3. Environments without credentials stay **unverified**; do not infer provider behavior from
   docs or send fabricated verification dates.
4. If a live check reveals a serializer/capability bug, open and fix it in `naru-llm-models`
   with a focused unit test first, then re-run the impacted provider check.

### Acceptance

- Every provider row has either a dated live verification or an explicit `unverified` note
  naming the missing credential/blocker.
- No credential values or secret request bodies are committed.
- Full reactor remains green after any adapter fix.

---

## Closure checklist

- [x] Track A merged with tests and user-guide parameter tables updated (2026-12-26).
- [x] Gate B0 decisions recorded; Track B implementation and visual evidence complete (2026-12-26).
- [x] Track C rows verified or explicitly left unverified with blocker reasons (2026-12-26 audit).
- [x] `README.md` post-v1 checklist updated; each completed track has a report under
      `documentation/done/`.
