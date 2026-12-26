# T4 task panel — done

Moved out of `todo/todo-ui.md` on 2026-12-25.

## The question the todo asked

> we need to restore a panel that shows current session's tasks and marks current task (hence
> current conversation) and allows swapping to other tasks

## Diagnosis

The new-UI commit (`27ccf219`) removed `TaskPane` from the session rail and moved it into
`InspectorPane` as the first child tab of the `Inspect` side tab. `TaskPane` already owned the
task list, the spawn tree and the selection callback that drives the transcript/inspector/input
task scope, but it was buried two tabs deep instead of being a visible panel beside the session list.

## Shipped

- `MainWindow.sessionRail(TaskPane tasks)` restores the vertical split: the session rail's header,
  filter and grouped session list stay on top, and the current session's `TaskPane` sits below
  (`resizeWeight 0.25`, `dividerLocation 0.45`). Welcome and hibernated-session previews pass
  `null` because there is no live session to show tasks for.
- `InspectorPane` no longer takes a `TaskPane` and no longer exposes a duplicate `Tasks` tab;
  `MainWindow.sideTabs` likewise takes only the session model.
- `TaskPane`'s list renderer makes the selected/current task unmistakable: the current row is bold
  with the list's selection foreground, while other rows keep their status colour.
- Added `TaskPane.selectedTaskId()` so tests and callers can read which conversation is current.
- Selecting a row still flows through `TaskPane.setTaskSelectionListener` to filter the transcript,
  rescope input/inspector/workbench to that task, and focus the Conversation tab.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl app/naru-desktop -Dtest=TaskMonitorTest,InputPaneLayoutTest test` | **9 tests, all green** |
| `mvn -o -B -ntp -pl app/naru-desktop test` | **356 tests, 0 failures, 0 errors** |
| `mvn -o -B -ntp install` (full reactor, offline) | **BUILD SUCCESS** |
