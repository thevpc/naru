# Token budget and prices

> **When to use this:** you want to know what a session or project has spent on
> model calls, group spend by task/model/provider/routine, or set token caps and
> prices. `/budget` lives in the optional `naru-budget` module; removing the jar
> stops the accounting without stopping the engine.

## Table of contents

- [1. Report](#1-report)
- [2. Scopes and grouping](#2-scopes-and-grouping)
- [3. Prices](#3-prices)
- [4. Labels](#4-labels)
- [5. Caps](#5-caps)
- [6. Cache accounting and routine attribution](#6-cache-accounting-and-routine-attribution)
- [7. Permissions](#7-permissions)

## 1. Report

```text
/budget
/budget --level=project
/budget --since=1h
/budget --user=alice --provider=openai
/budget --from=2026-12-01T00:00:00Z --to=2026-12-02T00:00:00Z
/budget --explain
```

The report is based on provider-reported token usage. `--explain` optionally
adds the request-size estimate, bucket shares and calibration line.

## 2. Scopes and grouping

`--level=session` (default) filters to the current session, `--level=task` to
the current task subtree, and `--level=project` to the shared project store.
Use `--group-by` for arbitrary flat tuples:

```text
/budget --group-by=provider,model
/budget --group-by=provider,task-name
/budget --group-by=routine
/budget --task=12
```

Transactions record built-in labels `provider`, `model`, `session`, `user`, and
for task calls `task-id`, `task-name`, `task-path`; an active `call`ed routine
adds `routine`. User labels never override built-in dimensions.

## 3. Prices

```text
/budget price list
/budget price set openai/gpt-4o input=2.5 output=10 cache-read=1.25
/budget price set openrouter input=1 output=2
/budget price unset openai/gpt-4o
/budget price refresh
```

Prices are per 1M tokens in `BigDecimal`. Resolution tries exact
`provider/model` then bare `provider`; no price means the call is reported as
`unpriced` rather than zero-cost. Prices are snapshotted on each transaction at
track time, so changing a price never rewrites past reports. `refresh` reads
structured public catalogs and never overwrites user-set entries.

## 4. Labels

```text
/budget label set module=billing tier=pro
/budget label list
/budget label unset tier
/budget label clear
```

Labels are stored with the task and inherited by spawned tasks when requested by
the spawn configuration. They are useful for building custom rollups with
`--label k=v` and `--group-by`.

## 5. Caps

```text
/budget cap set daily --max-tokens=100000 --warn-percent=80 --scope=session
/budget cap set billing --max-tokens=500000 --label module=billing
/budget cap list
/budget cap unset daily
```

A matching cap emits a `budget-cap-alert` event and task warning at the warning
threshold and refuses further model calls once exceeded. Caps apply to matching
label selectors (session, task, model or any label such as `routine`), and a cap
scoped to another session does not affect this one.

## 6. Cache accounting and routine attribution

The report includes `cache-hit` per row: a percentage when reporting providers
had cache data, `n/a` when none did, and `partial` when only some did. Cache
read/write tokens are normalized per provider adapter before reaching the
accounting seam.

Spend inside a `call`ed routine carries the `routine` label of the top task
frame while keeping the task identity, so `/budget --group-by=routine` separates
routine spend without losing task rollup.

## 7. Permissions

`price set|unset|refresh` and `label set|unset|clear` are checked as `update` on
the `budget` resource. The built-in permissions deny this to **agent** actors
(humans remain allowed), while reading the report stays allowed to both.
