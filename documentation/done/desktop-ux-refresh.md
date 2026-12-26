# Desktop UX refresh — done

Completed on 2026-12-26. Closes **Track B** of
`documentation/plans/remaining-feature-closure.md` and the decisions/phases in
`documentation/plans/desktop-ux-refresh.md`.

## Decisions recorded

- **Direction:** Graphite dark (`#0B1020` canvas, cyan accent) for dark; Paper light (`#F7F9FC`
  canvas, cyan-blue accent) for light. One palette table, no third bespoke palette.
- **Default theme:** `Follow system`, with explicit `Graphite (dark)` and `Paper (light)` choices
  in Settings. Legacy FlatLaf class-name preferences continue to resolve.
- **Icons:** drawn 16 px line icons (`IconFactory`) in the control's foreground; no colour emoji
  in the main chrome, composer, plan board or provider marks.
- **Grid:** 48 px title bar, 240 px session rail at 100 % (grows with the type ladder), a
  920 px centred transcript measure, and a full-width composer (owner follow-up: the cap made
  the prompt field look too small on wide windows).
- **Reduce motion:** a persisted Settings checkbox; it makes hover states cross instantly and
  stops the fade clocks.

## What landed

- **Tokens and theme foundation:** `ui/UiTheme.java` owns both palettes, semantic roles, spacing,
  radii, syntax roles, contrast helpers, system-dark detection, `installIntoUIManager`, and a
  listener list. `NaruDesktop` resolves `system` / `dark` / `light` (plus legacy classes), writes
  `UiTheme` tokens into `UIManager`, updates every open window's component tree and repaints
  custom-painted panes. `UiPalette` delegates to the same tokens.
- **Colour audit:** hard-coded `new Color(...)`/named colours are gone from production UI code
  outside `UiTheme`, `UiPalette`, `BlockStyle` and `GroupPresets`' stored colour parsing. Syntax
  palettes (`ComposerSyntax`, `MarkdownSyntax`, `MsgText`) read `UiTheme` syntax roles and refresh
  on theme change.
- **Chrome and rail:** title bar is 48 px with a project pill, drawn window/settings controls and
  the existing drag/double-click/resize paths. The session rail uses non-HTML `SessionCell`/
  `GroupCell` rows, shape-coded status dots (filled, ring, triangle, hollow), a search field,
  an empty state, a `New session` action and `Ctrl+N`.
- **Transcript and composer:** cards use flat themed layers with role icons and sentence-case
  speakers; user rows are tinted with an accent rule, assistant prose stays on the canvas.
  Tool rows recede; `StatusDot` supports four shapes. The composer is a rounded `surfaceSunken`
  card using the available pane width, with drawn send/run/stop/queue/attach/model icons, a single accent Send
  fill, inline validation in `danger`, and hidden empty metrics in the status strip.
- **Settings and dialogs:** Settings has `Appearance`, `Sessions`, `Models`, `Advanced`; Theme
  (`Follow system`/Graphite/Paper), `Text size` with a `Reset` action, and `Reduce motion`.
  Dialogs use themed surfaces, drawn close icons, accessible names and focus-cycle/escape paths.
- **Accessibility and hygiene:** icon-only controls carry tooltips and accessible names; state
  uses shape + text as well as hue; both palettes meet contrast targets; a hygiene test keeps raw
  colours and the removed emoji out of production sources.

## Verification

- `UiThemeTest` (6 tests): WCAG contrast on both palettes, active-palette selection, listener
  add/remove, deterministic system override, layout tokens, live `NaruDesktop.applyTheme`
  switching (`dark` → `light`) with `UIManager` tokens and listener notification.
- `IconFactoryTest` (2 tests): every icon paints inside its box using the control foreground.
- `SettingsPaneTest` (2 tests): sections, theme list/callback, text-size slider and Reset,
  reduce-motion preference toggle and restore.
- `UiRefreshHygieneTest` (2 tests): no raw colours outside theme owners; removed emoji stay gone.
- `HoverFaderTest` (8 tests, +1): reduced motion crosses instantly without starting the fade
  clock.
- Follow-up fixes: `ColorUIResource` tokens so live theme switches update existing panels;
  composer uses the full pane width (920 px cap removed); dialogs auto-fit their body text;
  opening sessions can be cancelled/deleted without blocking on boot
  (`NaruSessionModelCancelBootTest`).
- Full desktop suite: **421 tests, 0 failures, 0 errors** (including all existing transcript
  virtualisation, echo/dedup, scroll, plan and composer tests).
- 1280×800 renders captured under Xvfb `:3` from the real `MainWindow` welcome page in both
  themes (`/tmp/opencode/naru-desktop-dark.png`, `/tmp/opencode/naru-desktop-light.png`): the
  dominant pixels are Graphite canvas/surface `#0B1020`/`#111827` and Paper canvas/surface
  `#F7F9FC`/`#FFFFFF`, confirming the installed palette reaches the painted window.
