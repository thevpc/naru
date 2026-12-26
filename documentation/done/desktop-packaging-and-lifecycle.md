# Desktop packaging and lifecycle — done

Completed on 2026-12-26. Closes the Phase 5 lifecycle gap identified in `NaruDesktop`'s own
javadoc: launchers, console escape, splash, single-instance guard, and window-state persistence.

## Launchers

- `NaruDesktop` gained public, no-argument `@NAppInstall`, `@NAppUpdate`, and `@NAppUninstall`
  hooks (the shape the Nuts application runtime invokes reflectively).
- `DesktopLauncher` owns the launcher files so the logic is testable in a temporary home:
  - installs `~/.local/bin/naru-desktop` (executable shell wrapper) and
    `~/.local/share/applications/naru-desktop.desktop` with the matching `Exec=` path;
  - `@NAppUpdate` refreshes both through the same install path;
  - `@NAppUninstall` removes both and reports whether anything was removed;
  - the wrapped command is overridable with `-Dnaru.desktop.launcher=...`.

## Console escape (`-c` / `--console`)

- `DesktopArgs` parses and strips the console switch, preserves the other desktop flags, and maps
  the desktop's `--project <dir>` spelling to the console processor's `--directory <dir>` so the
  escape lands in the same folder. `--session/-s` and `-d` pass through unchanged.
- `NaruDesktop.run()` detects the switch, runs `NaruCmdLineProcessor` in-process, and returns
  before creating any Swing window or touching the single-instance lock.
- `NaruDesktop.main()` skips `NSwingUtils.prepareUI(args)` for a console invocation so it works
  without a display.

## Lifecycle and window state

- `SingleInstanceGuard` takes an OS advisory file lock at `~/.naru/desktop.lock`; a second launch
  reports that the desktop is already running and exits cleanly. The lock is released on close or
  process exit automatically, and the guard handles overlapping JVM locks too.
- `WindowState` is a pure value record with `encode`/`decode`, centered defaults, and `fit(area)`
  clamping for missing monitors, oversized bounds, and minimum usable size.
- `MainWindow` now:
  - restores persisted normal bounds and maximized state (`applyWindowState`), choosing the work
    area of the monitor the window was saved on when it still exists;
  - persists its geometry on `windowClosing` through `NaruDesktop.saveWindowState`;
  - keeps the normal bounds across maximize/restore.
- `StartupSplash` shows a small branded `JWindow` for one event turn while the first frame is
  being built and closes it in a `finally` block; headless launches receive `null`.

## Tests

| Command | Result |
| --- | --- |
| `DISPLAY=:3 mvn -o -B -ntp -pl app/naru-desktop -am -Dtest=WindowStateTest,SingleInstanceGuardTest,DesktopLauncherTest,DesktopArgsTest,StartupSplashTest -Dsurefire.failIfNoSpecifiedTests=false test` | **11 tests, green** (`WindowStateTest` 4, `DesktopArgsTest` 4, `SingleInstanceGuardTest` 1, `DesktopLauncherTest` 1, `StartupSplashTest` 1) |
| `DISPLAY=:3 mvn -o -B -ntp install` | **BUILD SUCCESS** (full reactor; run after the Phase 5 changes) |

Coverage includes geometry encode/decode rejection, default centering, monitor-fit clamping,
single-instance acquire/refuse/reacquire, launcher script/desktop-entry contents and executable
bit, argument filtering/project mapping, Nuts annotation method shape, and splash show/close.
