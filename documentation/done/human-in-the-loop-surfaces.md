# Human-in-the-loop across library, console and desktop — done

Completed on 2026-12-26 after the N1 approval core. The same ASK → ticket →
decision workflow is usable from all three surfaces.

## Library

- `NaruAccessEffect.ASK`, `NaruAccessDecision.requiresApproval()` and the
  `NaruApprovalBroker` / `NaruApprovalTicket` API (session extension `"approvals"`).
- `NaruAccessGuard.consumeApproval(...)`, `requestApproval(...)` and
  `approvalMessage(...)` are the single enforcement seam used by tool and
  directive dispatch.
- `NaruApprovalBroker.of(session)` is the API-level lookup (mirrors
  `NaruPermissionStore.of`), so hosts do not need the extension jar on their
  compile classpath.
- Creating a pending ticket now appends an engine history line
  (`approval apr-N requested: ...`) and fires `approval-requested`, in addition
  to the existing `approval-decided` event and history line on decision.
- Pending tickets, decisions and one-shot allowances persist through the
  extension state; `approve --always` installs a session ALLOW rule ahead of the
  ASK rule.

## Console

- `/approval list` lists pending tickets with task, action/resource/locator,
  actor and matched rule; `/approval approve <id> [--always]` and
  `/approval deny <id>` decide them. `/approval` with no arguments lists.
- The blocked model call returns the stable `APPROVAL REQUIRED <id>: ...` text
  and the request is visible in task history; agents are denied `/approval` by
  the built-in policy.

## Desktop

- New `ApprovalsModel` projects the session broker (found via
  `NaruApprovalBroker.of`) into an EDT-confined view-model; it polls with the
  session's existing 2 Hz task refresh and exposes `approve(id, always)`,
  `deny(id)`, pending/tickets and listener notifications.
- New `ApprovalsPane` inside the **Permissions** tab shows pending requests
  first, the exact actor/action/resource/rule/reason detail, and
  **Approve once**, **Approve always**, and **Deny** buttons wired to the same
  broker as the console. Decided tickets stay visible with their status.
- `MainWindow` now instantiates the real `PermissionsPane` and `ApprovalsPane`
  instead of the placeholder text. `openPermissions(ruleId)` selects the rule,
  `openApproval(ticketId)` selects a pending ticket, and
  `selectedPermissionRule()` / `selectedApprovalTicket()` report what is
  selected.
- Approval-request tool cards in the transcript get a popup jump to the
  pending ticket in the Permissions tab (`PermissionsText.isApprovalRequest`,
  `approvalTicketId`, `TranscriptPane.setJumpToApproval`).

## Tests

- `NaruApprovalsTest` (permissions module): library lookup, request history,
  approve once/always/deny, console directives and agent denial.
- `ApprovalsModelTest` and `ApprovalsPaneTest` (desktop): pending projection,
  approve once/always, deny, missing-extension state, selection retention and
  listener refresh.
- `PermissionsTextTest`: approval-request recognition and ticket id parsing.

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl modules/permissions/naru-permissions-impl -Dtest=NaruApprovalsTest test` | **6 tests, green** |
| `mvn -o -B -ntp -pl app/naru-desktop -Dtest=ApprovalsModelTest,ApprovalsPaneTest,PermissionsPaneTest,PermissionsTextTest test` | **12 tests, green** |
