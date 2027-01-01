# ACP approvals and pending-input query methods — done

Completed on 2027-01-01.

- Added ACP custom methods for human-in-the-loop operations:
  - `session/approvals` returns `{sessionId, available, tickets}` from the session's
    approval broker;
  - `session/approval/decide` accepts `ticket`/`id`, `approve`/`decision`, `always` and
    returns the updated ticket;
  - `session/inputs` returns user-facing pending input requests.
- `NaruAdaptersTest` covers ACP `ASK` read/write approval (list, approve once, retry
  succeeds), pending-input listing, and answering through a subsequent
  `session/prompt`.
