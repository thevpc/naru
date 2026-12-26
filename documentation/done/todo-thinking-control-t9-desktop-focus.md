# T9 Desktop focus tests under a real window manager — done

Moved out of `todo/todo-thinking-control.md` on 2026-12-25.

## The question the item asked

> `ComposerAreaTest` has focus-dependent assertions that previously failed with
> `the composer never became the focus owner` in a bare/unfocused display. Keep
> the full desktop suite passing in a supported environment; if a skip path is
> used it must be narrow and explicit, never weakening `awaitFocus`.

## Verification

No production or test change was needed in the current tree.

- Current desktop environment (`DISPLAY=:1`, KWin/Wayland via XWayland):
  full `mvn -o -B -ntp install` ran the desktop suite — **366 tests, 0 failures,
  0 errors, 0 skipped**, including `ComposerAreaTest` **15/15**.
- Bare virtual display (no window manager), matching CI's `xvfb-run` shape:
  started `Xvfb :99 -screen 0 1280x1024x24` and ran
  `DISPLAY=:99 mvn -o -B -ntp -pl app/naru-desktop -Dtest=ComposerAreaTest test`
  — **15 tests, all green**. The existing `awaitFocus` retry loop acquired focus;
  no assertion was weakened or skipped.
- CI already runs the suite under `xvfb-run --auto-servernum mvn -B -ntp install`
  (`.github/workflows/build.yml`), so the supported CI path is consistent with
  these runs.

## Gate

| Run | Result |
| --- | --- |
| full reactor `mvn -o -B -ntp install` (desktop suite) | **366 tests, all green** |
| `DISPLAY=:99` (bare Xvfb) `mvn -o -B -ntp -pl app/naru-desktop -Dtest=ComposerAreaTest test` | **15 tests, all green** |
