# N6 Run graph, trace, and replay cockpit — done (trace slice)

Moved out of `todo/todo-next-features.md` on 2026-12-26.

## Shipped

- New `NaruRunTrace` API (`net.thevpc.naru.api.task`):
  - builds a read-only task tree from a session: task id/parent/name/status/model,
    held/foreground/conversation flags, creation/end time, error, history message
    count, tool-call count, ordered children;
  - `formatPlain()` / `formatPlain(Node)` renders the tree with status, model,
    history/tool counts, duration/age and errors; `toElement()` serializes it.
- `/task tree [<id>]` added to `NaruTaskDirective`, showing the tree or a
  selected subtree with task counts/status/errors.
- Desktop `NaruSessionModel.runTrace()` exposes the same trace snapshot to the
  existing TaskPane tree/drill-down (which already renders live parent/child
  tree, status, detail, frames and actions).

## Tests

`NaruRunTraceTest` verifies tree construction, parent/child ordering, history and
tool-call counts, status/flags, rendered tree text and JSON element output.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl core/naru-impl -Dtest=NaruRunTraceTest test` | **1 test, green** |
