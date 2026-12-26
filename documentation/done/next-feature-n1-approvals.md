# N1 Human-in-the-loop approvals — done

Moved out of `todo/todo-next-features.md` on 2026-12-26.

## Shipped

- `NaruAccessEffect.ASK`, `NaruAccessDecision.ask(...)`, `requiresApproval()`;
  `NaruPermissionRule` / policy evaluation now return `ASK` (not allowed) and
  `NaruPermissionsUtil` accepts `--effect=ask` / `approval`.
- New API types `NaruApprovalTicket` and `NaruApprovalBroker` (session extension
  `"approvals"`). Ticket state includes task, resource/action, actor, matched rule,
  status, timestamps, and persists in session state.
- New `NaruApprovalsExtension`:
  - deduplicated pending ticket per task/resource/action/actor;
  - approve-once one-shot allowance consumed by the next exact retry;
  - approve-always installs a session-scoped ALLOW rule ahead of the ASK rule;
  - deny records denial without granting access;
  - decisions append an engine history message and fire `approval-decided`;
  - pending tickets are saved/loaded through the extension state.
- Central tool dispatch and directive dispatch handle ASK: consume allowance,
  else request ticket and return `APPROVAL REQUIRED <id> ...`; no broker means
  fail-closed error.
- `/approval list|approve <id> [--always]|deny <id>` added to permissions
  directive provider; agents are denied `/approval` by the built-in policy.

## Tests

`NaruApprovalsTest` (6 tests):
- ASK decision shape and effect aliases;
- blocked tool dispatch creates `apr-1`, state round-trip keeps pending ticket,
  approve-once allows exactly one retry, then `apr-2` requires approval;
- approve-always creates session ALLOW rule before ASK rule and lets the call run;
- deny keeps call blocked and missing ticket errors;
- approval extension is discovered by default sessions;
- agents cannot list/decide approvals.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl modules/permissions/naru-permissions-impl -Dtest=NaruApprovalsTest test` | **6 tests, green** |
