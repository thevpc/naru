# Planning

> **When to use this:** you want the agent to break a large goal into an explicit
> dependency graph before doing any work — a migration, a refactor, a multi-file
> feature — so that the order of work is visible, reviewable and changeable by you
> instead of being improvised turn by turn. The agent writes the plan; **you** decide
> whether it runs.

Planning lives in the optional `naru-tools-plan` extension. Remove that jar from the
classpath and planning disappears; nothing in `naru-api` or `naru-impl` refers to it.

---

## Table of contents

- [1. The model](#1-the-model)
- [2. Quick start](#2-quick-start)
- [3. Item and plan statuses](#3-item-and-plan-statuses)
- [4. Directives](#4-directives)
- [5. Tools](#5-tools)
- [6. Validators](#6-validators)
- [7. Referring to plans and items](#7-referring-to-plans-and-items)
- [8. Activation is human-only](#8-activation-is-human-only)
- [9. Persistence](#9-persistence)
- [10. Worked example](#10-worked-example)
- [11. Execution loop, retries and preemption](#11-execution-loop-retries-and-preemption)
- [12. Troubleshooting](#12-troubleshooting)

---

## 1. The model

A **plan** is a goal plus a set of **items**. Items form a directed acyclic graph:
an item's dependencies must reach `done` before it becomes runnable.

The division of authority is deliberate:

| Actor | May do |
|---|---|
| **The model** | Create plans, add items, report progress (`running` / `validating` / `blocked`), read plans. |
| **You** | Activate, deactivate, reopen, and delete plans. Decide *whether* work runs. |

The model **cannot** mark an item `done` and **cannot** activate a plan. Completion
passes through the item's validator, and activation has no tool equivalent at all.
This is what stops a model from quietly deciding that its own plan is finished.

Items with every dependency satisfied are `ready`. The rest become ready automatically
as their dependencies finish — you never promote anything by hand.

---

## 2. Quick start

```text
/mode planning
```

In planning mode the agent is read-only and is instructed to build the graph first.
Then, in ordinary conversation:

```text
> I need to migrate this project to Java 21. Plan the work first.
```

The agent calls `plan_create` and replies with the rendered plan:

```text
Plan 81425562 - migrate the build to Java 21
  89187d2c (ready) Survey every module for deprecated APIs
  c6cd99ac (pending) Add the toolchain and release profile  <- after: 89187d2c
  6151692c [model_review] (pending) Port core/naru-api  <- after: c6cd99ac
  154ddeb8 (pending) Port core/naru-impl  <- after: c6cd99ac
  ecb1acc2 (pending) Port every extension  <- after: 6151692c 154ddeb8
  26b23708 [user_approval] (pending) Cut the release  <- after: ecb1acc2
```

Read it. Edit it by asking for a change, or discard it. When you are satisfied:

```text
/plan show
/plan activate 81425562
```

`81425562` is the plan's 8-character prefix — you never need to paste a full UUID.

> **Execution:** once activated in an executing mode (`implement`), ready items are
> dispatched as tasks, their dependencies advance automatically, and each item passes
> its validator before it becomes `done`. See
> [Execution loop, retries and preemption](#11-execution-loop-retries-and-preemption).

---

## 3. Item and plan statuses

### Item statuses

| Status | Meaning | Set by |
|---|---|---|
| `pending` | Waiting on at least one dependency. | Derived |
| `ready` | All dependencies `done`. Runnable. | Derived |
| `running` | A task is working on it. | Model (`plan_update`) |
| `validating` | Work finished, judge is deciding. | Model (`plan_update`) |
| `blocked` | Cannot proceed. **Always give a reason in `notes`.** | Model (`plan_update`) |
| `done` | Finished and judged acceptable. | The validator only |
| `failed` | Finished and rejected. | The validator only |

`pending` and `ready` are **derived**, never stored as truth. Any change to the
dependency graph or to a dependency's status recomputes them, so the graph cannot
drift out of sync with itself. An item whose dependency points at a deleted item
stays `pending` rather than silently becoming runnable.

### Plan statuses

The plan's status is always derived from its items — it is not stored:

| Status | When |
|---|---|
| `pending` | No items, or every item still waiting on a dependency |
| `active` | At least one item is `ready`, `running` or `validating` |
| `blocked` | Nothing runnable, and at least one item is `blocked` or `failed` |
| `completed` | Every item is `done` |

---

## 4. Directives

All plan management is a single directive, `/plan`. It is a **human** interface —
there is no tool that does any of this.

| Command | Effect |
|---|---|
| `/plan` | Show the active plan, or list all plans if none is active. |
| `/plan show` | Same as `/plan`. |
| `/plan show <id>` | Show one plan by id or unique prefix. |
| `/plan show all` | List every plan with status and progress. |
| `/plan list` | List every plan with status and progress. |
| `/plan create <goal…>` | Create a plan holding only its goal. It is **not** activated. |
| `/plan goal [--plan=<id>] <text…>` | Restate a plan's goal. |
| `/plan add [--plan=<id>] <text…> [--after=<item>] [--key=<k>] [--validator=<k>]` | Append an item. |
| `/plan edit [--plan=<id>] <item> [<text…>] [--notes=<t>|--no-notes] [--validator=<k>]` | Change an item's text, note or validator. |
| `/plan note [--plan=<id>] <item> <text…>` | Replace an item's free-text note. |
| `/plan remove [--plan=<id>] <item>` | Drop an item and the edges pointing at it. |
| `/plan activate [<id>]` | Make a plan the active one. |
| `/plan deactivate` | Stop treating a plan as active. Progress is kept. |
| `/plan reopen <item-id>` | Reopen one finished item of the active plan. |
| `/plan clear [<id>]` | Delete a plan, or the active plan when no id is given. |
| `/plan help` | Directive help. |

Every write verb takes an optional `--plan=<id>`. Without it the verb acts on the
**active** plan; with it the verb acts on the named plan **without changing which plan
is active**. The desktop's Plan panel offers the same target, so you can shape a dormant
plan before deciding to run it. The write verbs are the human equivalent of
`plan_create` and `plan_update`, and like them they can never mark an item `done` or
activate a plan.

In the desktop, the Plan tab lists every registered plan as a row. The tab appears only
when the `naru-plan` extension is installed. The active plan is listed first and opened by
default; click another row to open it. Each row carries **▶ / ⏸** to enable or disable
that plan, **＋** to add an item, and **🗑** to delete the whole plan. In the open plan,
click the goal or an item's sentence to edit it, and use **×** to remove an item. Deleting
a plan is immediate and cannot be undone.

The panel reads and writes through the extension's `NaruPlanService`, not by composing
`/plan` lines. Both paths reach the same graph and the same rules, so the directives above
remain the human and model interface while a click stays a direct service call.

A listing looks like this:

```text
81425562-bc0a-460e-925f-3317f04eeb93 active 0/6 - migrate the build to Java 21
3f9a1c22-7d41-4a0e-b0c8-1e2f3a4b5c6d pending 2/5 - triage the flaky integration suite
```

That is `<plan id> [<active>] <status> <done>/<total> - <goal>`.

### Notes on individual commands

- **`/plan activate`** selects the plan and, when the session is running in an
  executing mode, dispatches its ready items according to `plan.maxConcurrency`.
- **`/plan deactivate`** stops dispatching and cancels the active plan's running
  item tasks; the interrupted items return to `ready` (their attempt is not burned)
  while completed items keep their progress. Activating a different plan preempts
  the previous active plan the same way.
- **`/plan reopen`** only accepts a **finished** item. Reopening a running or blocked
  item is refused, because that would desynchronise the item's bookkeeping from the
  task doing the work. A reopened item becomes `ready` again immediately; its
  dependents go back to `pending`.
- **`/plan reopen --cascade`** is currently **refused** with an explanation. The
  cascade logic exists in the engine and is covered by tests, but the directive will
  not run it without an explicit confirmation flow, because cascading discards the
  validation of every downstream item.
- **`/plan clear`** matches the plan id **exactly**, unlike `show` and `activate`
  which also accept a unique prefix. This asymmetry is a known wart; copy the full id
  from `/plan show all` when deleting.

---

## 5. Tools

These are model-callable, and all are tagged `plan`. A task only sees them once the
`plan` tag has been granted — see [Activation is human-only](#8-activation-is-human-only).

| Tool          | Purpose                                                |
|---------------|--------------------------------------------------------|
| `plan_create` | Create a plan from a goal and a list of items          |
| `plan_add`    | Append items to an existing plan, reusing existing keys |
| `plan_update` | Report progress on one item                            |
| `plan_get`    | Read a plan's items, statuses and dependencies         |
| `think`       | Untagged scratchpad; always available, changes nothing |

### `plan_create`

| Argument               | Type      | Required | Meaning                                         |
|:-----------------------|-----------|----------|-------------------------------------------------|
| `goal`                 | string    | yes      | Overall goal                                    |
| `items`                | array     | yes      | The items of the plan                           |
| `items[].description`  | string    | yes      | What this item must accomplish                  |
| `items[].key`          | string    | no       | Short name other items reference in `dependsOn` |
| `items[].dependsOn`    | string[]  | no       | Keys of items that must finish first            |
| `items[].validator`    | enum      | no       | `none`, `model_review`, `user_approval`         |

Give an item a `key` whenever another item must wait for it, and list those keys in
`dependsOn`. A plan is rejected outright if the result would contain a cycle, and a
rejected batch leaves the plan exactly as it was. Keys are remembered for the life of
the plan, so a later batch can still refer to `survey` rather than a UUID.

### `plan_add`

| Argument              | Type   | Required | Meaning                                             |
|:----------------------|--------|----------|-----------------------------------------------------|
| `plan_id`             | string | no       | Plan id/prefix; defaults to the active plan         |
| `items`               | array  | yes      | Items to append (same fields as `plan_create`)       |
| `items[].description` | string | yes      | What this item must accomplish                      |
| `items[].key`         | string | no       | Short name other items reference in `dependsOn`      |
| `items[].dependsOn`   | string[] | no     | Keys already in the plan or in this batch           |
| `items[].validator`   | enum   | no       | `none`, `model_review`, `user_approval`             |

`plan_add` extends an existing plan without replacing earlier items; the plan's
existing declaration keys stay in scope for new dependencies.

### `plan_update`

| Argument  | Type   | Required | Meaning                                       |
|-----------|--------|----------|-----------------------------------------------|
| `item`    | string | yes      | Item id, or a unique prefix of it             |
| `status`  | enum   | yes      | `running`, `validating` or `blocked`          |
| `notes`   | string | no       | Progress notes, or the reason you are blocked |
| `plan_id` | string | no       | Defaults to the active plan                   |

`done` is deliberately absent. Asking for it returns an error explaining that
completion goes through the validator.

### `plan_get`

| Argument | Type    | Required | Meaning                                             |
|-----------|--------|----------|-----------------------------------------------------|
| `plan_id` | string | no       | Defaults to the active plan; `all` lists every plan |

---

## 6. Validators

An item's validator is the gate that decides whether its output counts as done.

| Validator | Meaning |
|---|---|
| `none` | No gate. The work finishing is enough. |
| `model_review` | A model must judge the output before the item is done. |
| `user_approval` | **You** must approve the output before the item is done. |

A gated item shows its validator in brackets in the rendered plan:

```text
  26b23708 [user_approval] (pending) Cut the release  <- after: ecb1acc2
```

Use `user_approval` for anything destructive or externally visible — cutting a
release, deleting data, sending mail. It makes the session stop and wait for you.

### How validation runs

When an item's executor task finishes successfully:

- `none` completes the item immediately (`done`).
- `model_review` marks it `validating` and runs a separate review task asking for
  `APPROVE` or `REJECT`; an approval completes it, a rejection consumes an attempt.
- `user_approval` marks it `validating` and parks a task on the session input
  channel (the same pending-input API as any other interactive question). Answer
  `yes` to approve or `no` to reject.

A failed executor task or rejected validator consumes one attempt. If attempts
remain (`plan.maxAttempts`, default 3) the item returns to `ready` with a note and
runs again; once exhausted it becomes `failed` with the reason in `notes`. An item
the executor explicitly marks `blocked` stays terminal until a human reopens it.

---

## 7. Referring to plans and items

Every plan and item has a UUID internally, but everything printed is an 8-character
prefix, and prefixes are accepted anywhere an id is:

```text
/plan show 81425562
/plan activate 81425562
/plan reopen 89187d2c
```

**Ambiguity resolves to nothing, not to a guess.** If a prefix matches more than one
plan or item, the lookup fails with a "no such plan/item" style error rather than
silently picking one. Copy a longer prefix if that happens.

---

## 8. Activation is human-only

The structural plan tools are tagged `plan`, and a task's tags are a permission
*floor* granted per task. A task without the `plan` tag cannot call `plan_create`,
`plan_update` or `plan_get`, so it cannot write to or read the graph through tools.

There is deliberately **no model-callable mode switch**. Activation happens only
through the `/plan activate` directive, so a model holding the `plan` tag can write a
plan and report on it but can never start one. The trade-off: the directive is not
scriptable from inside a routine, by design.

> **Note on visibility:** the tag gates the *tools*, not the prompt. The active plan
> is rendered into the context of every task that reads system sources, whether or not
> it holds the `plan` tag — the extension declares itself relevant to all tasks. So an
> untagged task can still *read* the plan in its context; it simply cannot change it.
> If you need the plan hidden as well as untouchable, that requires making the
> extension relevance conditional on the tag.

```text
/context
```

shows which tags and tools the current task actually has.

### Modes: an active plan is only *live* in an executing mode

Being active and being worked through are different things. A plan is dispatched only
when the conversation is in a mode that declares itself for carrying out work — a
`ModeIntent.EXECUTING` mode such as `implement`. Everywhere else (`default`, and the
read-only `plan` mode) an active plan is **dormant**: it is chosen, nothing is being
run for it, and the desktop's Plan panel greys it out and says so.

This is also why the plan directive refuses `/plan activate` while `plan` mode is
active, and why switching into `implement` with exactly one unfinished plan picks that
plan up for you rather than making you type `/plan activate` as well.

---

## 9. Persistence

Plans are per session and survive restarts. They live in the session's own state
file, which the plan extension owns:

```text
<session folder>/ext/plan.tson
```

Nothing else in the session format changes when plans are added, and removing the
extension simply stops reading and writing that one file. A plan that holds no items
at all is still saved; an extension with nothing to persist deletes its file rather
than leaving a stale one behind.

Plans written by the pre-DAG build used a flat step list and are **skipped** on load
rather than misread, so upgrading leaves your session usable.

---

## 10. Worked example

A plan created with a diamond dependency and two gates:

```text
Plan 81425562 - migrate the build to Java 21
  89187d2c (ready) Survey every module for deprecated APIs
  c6cd99ac (pending) Add the toolchain and release profile  <- after: 89187d2c
  6151692c [model_review] (pending) Port core/naru-api  <- after: c6cd99ac
  154ddeb8 (pending) Port core/naru-impl  <- after: c6cd99ac
  ecb1acc2 (pending) Port every extension  <- after: 6151692c 154ddeb8
  26b23708 [user_approval] (pending) Cut the release  <- after: ecb1acc2
```

`Port every extension` waits on **both** core modules — the fan-out. After the first
two items finish, the graph unblocks exactly what it should, `notes` are preserved,
and the plan stays `active`:

```text
Plan 81425562 - migrate the build to Java 21
  89187d2c (done) Survey every module for deprecated APIs -- found 14 call sites, 3 are unreachable
  c6cd99ac (done) Add the toolchain and release profile  <- after: 89187d2c -- maven-toolchains pinned to 21
  6151692c [model_review] (ready) Port core/naru-api  <- after: c6cd99ac
  154ddeb8 (ready) Port core/naru-impl  <- after: c6cd99ac
  ecb1acc2 (blocked) Port every extension  <- after: 6151692c 154ddeb8 -- cannot start until both core modules are ported
  26b23708 [user_approval] (pending) Cut the release  <- after: ecb1acc2
```

Reading the annotations:

- `89187d2c (done) ... -- found 14 call sites` — status, then the recorded note.
- `[model_review]` — the gate that must pass before this counts as done.
- `<- after: 6151692c 154ddeb8` — the two items it waits on.
- `ecb1acc2 (blocked)` — the agent reported it cannot proceed, and said why.

Notice that completing `89187d2c` promoted `c6cd99ac` on its own, and completing that
one promoted two items. There is no "unblock" step to forget.

### Adding items later

The agent can extend an existing plan with more items that depend on existing ones by
key, and the plan keys from its first batch are still in scope. Ask for the addition
in plain language rather than rebuilding the plan.

---

## 11. Execution loop, retries and preemption

The plan extension owns a dispatcher that runs while the session is active and an
executing task is present (`implement` mode):

- Ready items are spawned as tasks in declaration order, up to
  `plan.maxConcurrency` (default `1`). Each executor task inherits the host
  task's tags/env/labels, receives the `plan` tag, and sees `planId`,
  `planItemId` and `planAttempt` in its task env.
- The executor reports progress with `plan_update`; when it finishes the
  dispatcher runs the item's validator as described in
  [Validators](#6-validators).
- Items exceeding `plan.maxAttempts` (default `3`) become `failed` with the last
  reason in `notes`.
- `/plan deactivate` or activating another plan cancels the running executor,
  review and approval tasks for the old plan, returns interrupted items to
  `ready`, and removes their attempt burn.
- `plan_add` exposes incremental graph extension to the model.

Both knobs are declared configuration keys (`plan.maxAttempts`,
`plan.maxConcurrency`) so they appear in `/settings` and can be set per session or
project. An item whose description starts with `/` is treated as a script (its
lines are statements) rather than a model prompt, which makes deterministic plan
steps possible. The generic `/input [--var=<name>] <prompt...>` statement asks one
line on the session's input channel (resumable and persisted); it is what
`user_approval` uses under the hood and is also usable directly in scripts.

---

## 12. Troubleshooting

**The plan extension is not installed in this session**
The `naru-tools-plan` jar is missing from the classpath, or default component
registration was disabled for that session. Planning is optional; without the jar, no
plan tools or `/plan` directive exist.

**`/plan` says "no active plan"**
Creating a plan does not activate it — that is a separate, explicit act. Use
`/plan show all` to list what exists, then `/plan activate <id>`.

**"no plan '...'" on activate, but the plan is listed**
Almost always an ambiguous prefix. `/plan show all` prints full ids; copy one.

**The agent says it cannot mark an item done**
Working as intended. It should report `validating` and let the validator decide. If
the item has `validator: none`, the work finishing is what completes it.

**`/plan reopen` refuses my item**
Only *finished* items (`done` or `failed`) can be reopened. Reopen the item that is
actually stuck instead.

**The agent does not see the plan tools**
The task lacks the `plan` tag. Check `/context` for the tag and the tool list. The
plan text itself is still added to the context — only the tools are withheld.
