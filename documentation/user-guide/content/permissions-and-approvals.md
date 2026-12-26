# Permissions and approvals

> **When to use this:** you want to control which tools, files, urls, shell
> commands, directives or models an actor may use; make an agent ask before a
> sensitive action; or approve/deny a pending request from the console or desktop.

## Table of contents

- [1. Rules and evaluation](#1-rules-and-evaluation)
- [2. Console commands](#2-console-commands)
- [3. Approval tickets](#3-approval-tickets)
- [4. Project policy file](#4-project-policy-file)
- [5. Settings and built-ins](#5-settings-and-built-ins)
- [6. Diagnostics and events](#6-diagnostics-and-events)
- [7. Library embedding](#7-library-embedding)

## 1. Rules and evaluation

Every request is an actor performing an action on a typed resource (`file`,
`dir`, `url`, `host`, `tool`, `directive`, `model`, `mcp-tool`, `shell`,
`process`, `env`, `task`, `session`, `skill`, or a custom type like `budget`).
Rules are evaluated in order; the first enabled match wins. Effects are `allow`,
`deny` or `ask`. The fallback default is `allow` unless configured or the
project file overrides it.

A statement carries the actor that authored it: statements from a user run as
the user, statements from an agent as that agent. Prompt input is stamped with
the session user even inside an agent task.

## 2. Console commands

```text
/permission list [--source=<source>]
/permission add deny-secrets --type=file --pattern='**/.env' --actions=r,w \
             --kind=agent --effect=deny
/permission add ask-shell --type=shell --pattern='*' --actions=x --effect=ask
/permission update ask-shell --effect=deny
/permission remove ask-shell
/permission move deny-secrets --before=devs-write-src
/permission default deny
/permission check --type=file --resource=src/A.java --action=w --actor=agent:x
/permission explain --type=url --resource=https://example.com --action=fetch
/permission doctor
```

`/fire perm.grant ...`, `/fire perm.revoke ...` and `/fire perm.default ...`
inject rules through events; `perm.grant` accepts the same fields as
`/permission add`.

## 3. Approval tickets

An `ask` rule produces a pending ticket instead of an immediate denial:

```text
/approval list
/approval approve apr-3
/approval approve apr-3 --always
/approval deny apr-3
```

- **Approve once** grants one use of that exact task/action/resource.
- **Approve always** installs a session `allow` rule ahead of the `ask` rule.
- **Deny** closes the ticket as denied.

The blocked tool or directive receives an `APPROVAL REQUIRED apr-3 ...` message,
and the request appears in the task history. The desktop **Permissions** tab has
an Approvals pane with the same Approve once / Approve always / Deny actions.
An approval broker may be absent (permissions module not installed): the request
then fails with a clear message rather than blocking forever.

## 4. Project policy file

Committed rules live in `.naru/permissions.tson` and are loaded on session start,
reload and session-directory change. A minimal file:

```tson
{
  defaultEffect: allow,
  rules: [
    {
      id: deny-secrets,
      resourceType: file,
      patterns: ["**/.env", "**/*.pem", "~/.ssh/**"],
      actions: [read, write],
      actorKind: agent,
      effect: deny,
      source: perm:project
    }
  ]
}
```

Rules added at runtime are stored in the session state; spawned agent rules have
source `perm:spawn:<taskId>` and are removed when the task ends.

## 5. Settings and built-ins

Config keys: `naru.perm.enabled` (default `true`), `naru.perm.defaultEffect`
(`allow` or `deny`; a project file overrides it), and `naru.perm.builtins`
(default `true`).

Built-ins always sit first and cannot be shadowed by user rules. They stop agent
actors from editing policy/approvals through `/permission` or `/approval`,
reading personal secrets, and mutating `/budget` prices or labels.

## 6. Diagnostics and events

- `/permission doctor` reports extension state, default effect, rule counts by
  source, project file presence, configured/unconfigured domains, and recent
  denials.
- `perm.policy-loaded` fires after project rules load or reload.
- `perm.denied` fires for each non-allowed decision (including `ask` gates) with
  actor, action, resource, effect, rule and reason; the extension also keeps a
  bounded recent-denial list for doctor.
- `task-terminated` is a second teardown path that removes ephemeral
  `perm:spawn:<taskId>` rules.
- A `perm.grant` event with `ttlMs=<milliseconds>` schedules automatic revocation
  of that rule after the delay; replacing the rule before then keeps the
  replacement.
- `/on perm.denied ...` can make a task react to its own denials.

## 7. Library embedding

`NaruAccessPolicy` is on `session.accessPolicy()`. `NaruApprovalBroker.of(session)`
returns the broker without depending on the permissions extension jar:

```java
NaruApprovalBroker broker = NaruApprovalBroker.of(session);
for (NaruApprovalTicket t : broker.pending()) {
    broker.decide(t.id(), true, false);
}
```

Hosts can also use `NaruPermissionStore.of(session)` to read/write the committed
project file. See `documentation/architecture/permissions.md` for the full API.
