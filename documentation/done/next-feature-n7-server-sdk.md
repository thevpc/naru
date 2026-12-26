# N7 Embeddable NARU server / SDK slice — done

Moved out of `todo/todo-next-features.md` on 2026-12-26.

## Shipped

- New `NaruHttpTurnServer` (`net.thevpc.naru.api.server`) using only JDK `HttpServer`:
  - bearer-token auth via constant-time comparison; token resolved from constructor
    argument, `naru.server.token` system property, `NARU_SERVER_TOKEN` environment
    variable, or workspace `server.token` / `naru.server.token` config;
  - `GET /health` with auth check;
  - `GET /sessions` lists durable sessions from the workspace catalog;
  - `POST /sessions` accepts optional JSON/plain id with validation;
  - `POST /sessions/{id}/turns` wakes/creates a durable session through
    `NaruSessionHandle`, submits one turn, and returns JSON status/answer;
  - `?stream=true` or `Accept: text/event-stream` returns SSE `chunk` events followed
    by a `result` event;
  - invalid ids/text return 400, auth failures 401, busy/conflict sessions 409.
- Sessions hibernate immediately after each turn (`hibernateAfter(Duration.ZERO)`),
  so state goes through the existing store boundary and reloads after restart.
- `Ex04TurnServer` updated to run on `NaruHttpTurnServer`, covering auth/health,
  session creation, plain results, SSE output, session listing and durable storage.

## Tests

- `NaruHttpTurnServerTest` (in `naru-agent-test`): starts the server, verifies 401
  unauthorized, health, session create/validation, scripted turn result, SSE
  chunks/results, then closes and starts a fresh workspace/server on the same
  project directory and verifies the session list and remembered conversation
  survive the restart.
- `Ex04TurnServer` run offline through `mvn -o -B -ntp -pl examples/library
  compile exec:java -Dexample=net.thevpc.naru.examples.Ex04TurnServer`.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl test/naru-agent-test -Dtest=NaruHttpTurnServerTest test` | **1 test, green** |
| `Ex04TurnServer` example | **starts, authenticates, runs turns/SSE, reloads** |
