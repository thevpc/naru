# T7 Policy scope and UI surfacing — done

Moved out of `todo/todo-thinking-control.md` on 2026-12-25.

## The question the item asked

> `--policy=lenient|strict` is stored per task (`NaruThinkingPolicy.POLICY_KEY`). There is no
> session/global default and the desktop control does not indicate which policy is active.
> Add session/global fallback mirroring the setting precedence, show `policy: strict` in the
> control tooltip/status, and ensure strict errors surface without changing the stored value.

## Shipped

- `NaruThinkingPolicy` now has `from(NaruSession)` (session > agent/global > config > system
  property > lenient), `source(NaruTask)`/`source(NaruSession)` returning the store that supplied
  the policy (`task`, `session`, `agent`, `config`, `system property`, `default`), `wireName()`,
  and setters `set(task, policy)`, `setSession(session, policy)`, `setGlobal(workspace, policy)`
  (null clears the override).
- `/thinking` supports:
  - `--policy=lenient|strict` on the task (existing);
  - `--session --policy=lenient|strict` for the session default;
  - `--global --policy=lenient|strict` for the process-wide agent env;
  - `--global` without `--policy` is rejected;
  - policy line now prints the source, e.g. `policy : strict (session)`.
- `--session` no longer swallows a following `--policy=...` option as its value.
- `ThinkingControl` appends `policy: strict` to its tooltip when strict is active, and a strict
  coercion refusal re-reads the stored setting first and then keeps the error text visible so
  `refresh()` cannot erase it.
- Tests:
  - `NaruThinkingSettingsTest.policyFollowsTaskSessionGlobalAndLenientPrecedence` covers
    lenient → global → session → task → clearing each scope;
  - `sessionAndGlobalPolicyDirectivesAndStrictRefusalLeaveTheStoredValueAlone` covers the
    directive scopes, strict refusal leaving the stored value unchanged, and global fallback;
  - `ThinkingControlPolicyTest` covers the desktop tooltip policy marker and strict refusal
    status while keeping the stored setting unchanged.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl test/naru-agent-test -Dtest=NaruThinkingSettingsTest test` | **26 tests, all green** |
| `mvn -o -B -ntp -pl app/naru-desktop -Dtest=ThinkingControlPolicyTest test` | **1 test, all green** |
| `mvn -o -B -ntp install` (full reactor, offline) | **BUILD SUCCESS** |
