# Plan execution loop, validators and incremental add — done

Completed on 2026-12-26. The planning extension is no longer only a persisted
graph: an activated plan is now dispatched, validated, retried and preempted.

## Implemented

- **Dispatcher (`NaruPlanExecutor`).** While the session is running and an
  executing-mode task exists (`implement`), ready items are spawned as tasks in
  declaration order up to `plan.maxConcurrency` (default `1`). Executor tasks
  inherit the host task's tags/env/labels, receive the `plan` tag, and get
  `planId`, `planItemId`, `planAttempt` in task env. Items whose description
  starts with `/` run as script statements; other descriptions become a focused
  model prompt.
- **Validators.**
  - `none` completes the item when the executor finishes successfully.
  - `model_review` marks the item `validating`, runs a separate review task
    asking for `APPROVE`/`REJECT`, and records the verdict; rejection consumes an
    attempt.
  - `user_approval` marks `validating`, parks a task on the session input channel
    via the new `/input` statement, and waits for a human `yes`/`no`.
- **Retry policy.** Failed executors and rejected validators consume an attempt;
  below `plan.maxAttempts` (default `3`) the item returns to `ready` with the
  reason in `notes`, otherwise it becomes `failed`. Explicit `blocked` stays
  terminal.
- **Preemption.** `/plan deactivate` or activating another plan cancels the old
  plan's running executor/review/approval tasks, returns interrupted items to
  `ready`, and does not burn an attempt for the interruption.
- **Incremental add tool.** `plan_add` exposes `addItems` to the model with the
  same item schema as `plan_create`; existing declaration keys remain in scope.
- **Core input statement.** `/input [--var=<name>] <prompt...>` is a persistent
  statement that parks a background task on `requestInput`, stores the answer in
  the named task variable (and statement result), and resumes on delivery.
- **Config keys.** `plan.maxAttempts` and `plan.maxConcurrency` are declared by
  `NaruPlanConfigKeysProvider` for `/settings` and `/set`.
- **Docs.** `documentation/user-guide/content/planning.md` now documents dispatch,
  validators, retries, preemption, `plan_add` and the config keys; the old
  "Not implemented yet" section is removed.

## Tests

- `NaruPlanExecutionTest` (7 tests): dependency dispatch, retry then success,
  exhausted attempts → failed, model review, user approval pending input,
  deactivation preemption, parallel concurrency.
- `NaruPlanAddToolTest`: incremental `plan_add` with existing-key dependency and
  validator.
- Existing plan suites (directives, mode switch, workflow, graph, service,
  reader, think gate) remain green.

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl modules/plan/naru-plan-impl test` | green |
