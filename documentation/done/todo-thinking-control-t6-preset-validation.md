# T6 User preset override file: validation and feedback — done

Moved out of `todo/todo-thinking-control.md` on 2026-12-25.

## The question the item asked

> `NaruThinkingPresets.loadUserPresets()` silently ignores a broken file or a row with an invalid
> capability declaration, because a bad preset must never break a model call. Record the load
> problems (path + row + message), expose them, and print them once in `/thinking` and
> `/model show` while keeping the silent fallback for calls.

## Shipped

- `NaruThinkingPresets.Problem(path, row, message)` with `describe()` naming the file and (when
  applicable) the 1-based row.
- `loadUserPresets()` now records:
  - unreadable/invalid TSON files (`cannot read presets: …`);
  - a root without a `presets` array (`expected a presets array`);
  - non-object rows;
  - rows missing `capability`/`thinking`;
  - invalid capability declarations;
  - invalid `asOf` dates (row kept, date dropped, warning recorded).
- `NaruThinkingPresets.problems()` exposes the current user problems; `reloadUserPresets()`
  gives hosts/tests a public refresh hook. Broken rows are skipped, valid rows and built-ins keep
  answering, and no exception escapes `forModel`/`capability` lookups.
- `/thinking` prints each current preset-file problem as a warning line (with `preset file <path>
  [row N]: …`), and `/model show` does the same.
- Tests:
  - `NaruThinkingPresetsTest.malformedUserRowsAreReportedWithPathAndRowWithoutBreakingLookups`
    covers all malformed-row shapes plus built-in/valid-row lookups and date dropping;
  - `anUnreadablePresetFileIsReportedAndBuiltInsStillAnswer` covers a broken TSON file;
  - `NaruThinkingSettingsTest.aMalformedPresetFileIsWarnedByThinkingAndModelShowWithoutBreakingLookups`
    verifies `/thinking` and `/model show` emit the file warning once and built-ins still resolve.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl core/naru-api -Dtest=NaruThinkingPresetsTest test` | **9 tests, all green** |
| `mvn -o -B -ntp -pl test/naru-agent-test -Dtest=NaruThinkingSettingsTest test` | **24 tests, all green** |
| `mvn -o -B -ntp install` (full reactor, offline) | **BUILD SUCCESS** |
