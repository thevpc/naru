# T8 conversation progress level — done

Moved out of `todo/todo-ui.md` on 2026-12-25.

## The question the todo asked

> i dont know why
> `addHistory(NaruMessage.engine(NMsg.ofC("[%s] invoke : %s", id(), op.toElement()).asFiner().withIntent(NMsgIntent.PROGRESS)));`
> ends up showing in the conversation by default, its 'finer' so it should not unless we raise the
> shown level (by the perhaps add a why to select that in the conversation when debug mode is on)

## Diagnosis

The engine-side rule was already in place: `NaruTaskImpl.publishToInteraction` drops live
`PROGRESS` lines below `FINE`, and `NaruTranscriptReplay` keeps a stored `engine` message on the
`PROGRESS` channel with its original level. The desktop's Conversation tab also already has a
`Level` selector (`Info` / `Debug` / `All`) whose default `Info` floor is `Level.INFO`; a
`FINER` (400) block is below that floor and is filtered out, while `Debug` lowers the floor to
`FINEST` and reveals it.

What was missing was a regression test for the exact `asFiner()` line from the report (the
existing test only covered `asDebug()`), so the behaviour could silently regress.

## Shipped

- Added `TranscriptPaneStreamTest.finerInvokeProgressLinesStayOutOfTheConversationUntilDebugIsChosen`:
  a stored `[1] invoke : /print hi` message built with `.asFiner().withIntent(PROGRESS)` is hidden
  at the default `Info` level, appears when the reader selects `Debug`, and disappears again when
  they return to `Info`.

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl app/naru-desktop -Dtest=TranscriptPaneStreamTest test` | **12 tests, all green** |
