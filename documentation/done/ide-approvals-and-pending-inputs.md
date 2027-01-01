# IDE adapter approvals and pending-input queries — done

Completed on 2027-01-01.

- `NaruIdeAdapter.initialize` advertises `approvals` and `inputs`.
- New IDE JSON-RPC methods:
  - `session/approvals` lists approval tickets and whether the approvals extension is installed;
  - `session/approval/decide` accepts `sessionId`, `ticket` (or `ticketId`/`id`),
    `approve` (or `decision`) and `always`, then returns the updated ticket;
  - `session/inputs` lists user-facing pending input requests for a session.
- `NaruAdaptersTest` covers the full approval flow through the IDE adapter (ASK block,
  list ticket, approve once, retry succeeds) and pending-input list/answer with requestId.
