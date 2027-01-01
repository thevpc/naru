# Library / web-app parity and AI-framework usability — done

Audited on 2026-12-29 from the library (`NaruWorkspace` / `NaruSessionHandle`), the
built-in web adapter (`NaruHttpTurnServer` + `NaruWebAdapter`), and the ACP/IDE adapters,
with the full `naru-profile-dev` feature set on the plain test classpath and
`java.awt.headless=true`.

## All features from a library / web app

- **Full feature set is loadable as a normal Maven dependency.** Adding
  `net.thevpc.naru.modules:naru-profile-dev` alongside `naru-impl` puts tools, model
  providers, session stores, LSP/formatter hooks, browser/image tools, MCP, permissions,
  approvals, RAG/memory, skills, plans, tasks and semantic/index features on the plain
  classpath. `NaruWorkspace.of()` / `NaruWorkspaceBuilder.of()` need no desktop or terminal.
- **Headless operation verified.** A headless workspace exposes the complete tool/config
  surface (`file_write`, `run_shell`, `git_status`, `web_fetch`, browser tools,
  `image_generate`, `ask_user`, `delegate_to_model`, planning, memory and code index), and
  discovers the permission store, approval broker and version store through API-level
  lookups (`NaruPermissionStore.of`, `NaruApprovalBroker.of`, `session.versionStore()`).
- **Server sessions are usable coding sessions by default.** Built-in HTTP/ACP/IDE sessions
  previously created tasks with no granted tool tags (the tag gate is fail-closed, so the
  model saw zero tools). `NaruServerSupport` now grants the full dev-harness tag vocabulary
  by default and honors `naru.server.tags` (workspace/agent env, system property or
  `NARU_SERVER_TAGS`; comma-separated list, `none` for text-only).
- **Web human-in-the-loop works end to end.** Turn results include `pendingInputs`;
  `GET /sessions/{id}/inputs` lists them and `POST /sessions/{id}/inputs` (or posting to
  `/turns` with the same sole pending request) answers one by `requestId`. The built-in web
  page prompts for the question and routes the next message to `/inputs`.
- **Web approvals work end to end.** `GET /sessions/{id}/approvals` returns the session's
  approval tickets and `POST /sessions/{id}/approvals/{ticket}` decides one
  (`{"approve":true,"always":false}`). The web page renders pending tickets with
  Approve / Always / Deny controls. ASK-gated tools stay visible in the model tool list so a
  call can produce a ticket; DENY remains hidden.
- **No accidental desktop dependency in feature code.** `java.awt.headless=true` works for
  workspace boot, tools, HTTP/ACP/IDE adapters and HITL. Desktop-only features are strictly
  the Swing application shell; browser automation uses Chromium/CDP when available and its
  HTTP/DOM fallback otherwise, and interactive MCP OAuth prints the authorization URL when
  no browser can be opened.
- **Deployment notes.** `NaruHttpTurnServer` remains loopback-bound by default; a remote
  web deployment uses `start("0.0.0.0", port)` (or another bind address) behind TLS/auth
  and a reverse proxy. The built-in web page is a dependency-free console (SSE streaming,
  image attachments, pending-input answering, approvals and turn cancellation), not a full
  multi-tenant account system; bearer-token auth protects the API. For production
  multi-user hosting, pass a per-user owner/actor and tune `naru.server.tags` plus the
  permission policy. Multi-project hosting should use one workspace per project (or
  separate servers) because a workspace carries one project directory.
- **Long-running work.** `NaruTurn.cancel()` works in the library, HTTP (`/cancel`), ACP
  (`session/cancel`) and IDE adapters; `shell_start`/`shell_output`/`shell_status`/
  `shell_kill` manage session-scoped background processes and are cleaned up on stop.
- **Durable reconnect/history.** `NaruSessionHistory` reads saved conversations without
  starting a session; HTTP exposes `GET /sessions/{id}/history` and `DELETE /sessions/{id}`,
  the built-in web client reloads history and deletes sessions, and ACP `session/load`
  replays durable history for editor reconnects.

## Usability versus LangChain / LangChain4j / Spring AI

**Good fit today**

- JVM-native agent runtime with durable sessions, turns, hibernation, idempotent retries,
  event logs, checkpoints and pluggable stores — stronger than typical in-process chain
  libraries for long-running or resumable agents.
- Broad first-party provider coverage with registrations, fallbacks, thinking controls,
  budgets and cost estimation; one API for chat, streaming, tool loops and embeddings.
- Production-oriented coding-agent tooling: filesystem/shell/Git/Maven/Java index,
  formatters, command diagnostics and real LSP diagnostics, file snapshots, browser/image
  tools, MCP tools/resources/prompts with streamable HTTP and OAuth, skills, plans,
  routines, subagents/profiles, custom commands, external/reference Git checkouts.
- Policy and HITL: ordered actor-aware allow/deny/ask rules, approvals, pending inputs and
  interactive surfaces in console, desktop, HTTP/web, ACP and IDE adapters.
- RAG primitives: embeddings API, RAG chunk/index/prompt pipeline, pgvector adapter and
  persistent memory search; plus Java-centric indexing/semantic tools.

**Where LangChain / LangChain4j remain stronger**

- Vast integration catalog: document loaders/parsers (PDF, Office, web), vector-store and
  retriever integrations, observability/tracing/evaluation platforms and community
  packages; NARU exposes extension points but ships a narrower first-party set.
- Functional composition APIs (LCEL/Runnable, LangChain4j AI Services/fluent ChatClient),
  Python/JS ecosystems and hosted tracing/eval services.
- NARU now provides `NaruStructuredOutput` for records/POJOs, nested collections/maps,
  schema generation and one-call structured prompts; LangChain4j/Spring AI still have
  more fluent chain/advisor and native JSON-schema ergonomics around model-specific
  structured-output flags.

**Where Spring AI remains stronger**

- Spring AI has Spring Boot auto-configuration, wider Actuator/metrics/tracing and
  WebMVC/WebFlux integration. NARU now also ships `naru-spring-boot-starter`
  (`NaruWorkspace`/optional HTTP server beans, health indicator and `/actuator/naru`
  endpoint), so basic Spring Boot embedding is available; Spring AI's broader Boot
  ecosystem and observability integrations are still deeper.
- Broader model modality coverage (speech/TTS/transcription/moderation/decision) and
  much larger vector-store and document-ETL catalog.
- Community/BOM maturity and Spring ecosystem conventions. NARU remains a microkernel
  runtime with a Nuts-based extension model and its own API first.

**Verdict**

- **Replacing Spring AI inside a Spring Boot application:** not a drop-in replacement.
  Use NARU beside Spring (or through its HTTP/ACP adapters) when durable sessions, tool
  execution, permissions, coding-agent features or MCP are the core need; keep Spring AI
  for Spring-native observability/starters/vector-store breadth when those dominate.
- **Replacing LangChain/LangChain4j for JVM agent applications:** viable for
  tool-using/durable agents, coding assistants and long-lived workflows, especially where
  persistence, HITL, permissions, MCP and local models matter. For rapid prototyping of
  document/RAG pipelines or large integration catalogs, LangChain4j (or calling it from a
  NARU tool) still has broader off-the-shelf coverage.
- **Best positioning:** a Java agent runtime/platform with a complete coding-agent profile,
  not a generic LLM utility library. The library/web surface is now feature-complete for
  running the full NARU toolset headlessly; ecosystem breadth (connectors, Spring
  starters, hosted tracing, structured-output ergonomics) remains the honest gap versus
  LangChain-style frameworks.

## Verification

- `LibraryWebParityTest` (3): headless classpath exposes the full tool/config/permission/
  approval/version surface; HTTP web turn runs a real tool call (`file_write`); `ask_user`
  parks with `pendingInputs`, `/inputs` lists and answers it; project permission file
  produces an approval ticket, `/approvals` lists it and `/approvals/{id}` approves it for a
  succeeding retry.
- `NaruStatementSerializationTest` (1): `PROMPT`, `SET` and `CALL` statements round-trip
  through the saved-statement names used by task frames (the reload path exercised by
  pending-input hibernation).
- Full reactor `mvn -o -B -ntp install` and desktop host-mode suite are the final gate.
