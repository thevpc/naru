# Quick wins — done

Moved out of `todo/todo-next-features.md` on 2026-12-26.

## Provider model-discovery diagnostics

- New `NaruModelDiscoveryIssue` (provider, kind `UNAVAILABLE|DISABLED|FAILED|
  EMPTY|FILTERED`, message, `describe()`, JSON element) and
  `NaruRegistry.modelDiscoveryIssues(session)`.
- `NaruRegistryImpl.modelsKeys` is the single discovery pass and now records why
  a provider was omitted: availability probe failure/unavailability, disabled
  registration, `findModelIds` exception class/message, empty catalog with the
  provider's `statusMessage`, or declared model filter that dropped every
  discovered model.
- `/model list` and `/model registered` print a `Provider model discovery
  issues` section with the provider cause and an actionable hint (configure
  `--apiKey`/env var, check quota/rate limit, check `--url` reachability, fix
  `--model/--models`, enable the registration, etc.). A fresh `/model
  registered` also triggers the discovery pass so stale diagnostics never hide
  a broken registration.
- Tests: `NaruModelDiscoveryIssuesTest` (registry) and
  `NaruModelDirectiveRegistrationTest` (both directives and hints).

## Isolated test user home

- Test workspaces now run with `naru.userHome` pointed at
  `${project.build.directory}/test-user-home` by default (overridable via the
  Maven property `naru.test.userHome`). Configured for the module parent
  (`modules/pom.xml`, covering both file and JDBC store modules),
  `test/naru-agent-test` and `app/naru-desktop`, mirroring `core/naru-impl`.
- No test reads or writes the developer's real `~/.naru` personal registration
  layer; the file-store module still uses per-test temp project folders for its
  store data.

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl core/naru-impl -Dtest=NaruModelDiscoveryIssuesTest test` | **2 tests, green** |
| `mvn -o -B -ntp -pl modules/llm/naru-llm-impl -Dtest=NaruModelDirectiveRegistrationTest test` | **36 tests, green** |
| `mvn -o -B -ntp -pl modules/naru-store-file test` | **75 tests, green** |
