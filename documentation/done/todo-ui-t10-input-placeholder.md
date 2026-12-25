# T10 input text disappears — done

Moved out of `todo/todo-ui.md` on 2026-12-25.

## The question the todo asked

> sometimes when opening a session, the input text does not show up, the only way to make it
> appear is to select (or unselect) a tag. resizing the window does not help

## Diagnosis

"Input text" was the empty composer's hint — `Ask anything — / for commands`. In
`ComposerArea.paintComponent` the hint was painted only when the field was empty **and** did not
own keyboard focus:

```java
if (!getText().isEmpty() || isFocusOwner()) return;
```

Opening a session can focus the composer (notably when a restored task is parked on a pending
prompt, where `showPrompt` calls `area.requestFocusInWindow()`), so the empty focused field painted
no hint. Clicking a tag chip above the composer moved focus to the chip; the next repaint passed
`!isFocusOwner()` and the hint appeared. Resizing repainted the same still-focused field, so it did
not change anything. The same rule also hid the hint after sending a message, since focus returns
to the cleared composer.

## Shipped

- `ComposerArea.showsPlaceholder()` is now the single package-private predicate for hint
  visibility: it returns `getText().isEmpty()` with no focus condition.
- `ComposerArea.paintComponent` uses that predicate; the focus listener that only existed to
  repaint the focus-dependent hint was removed.
- Added `ComposerAreaPlaceholderTest` covering the predicate across empty, typed and cleared states.

## Deviations from the plan

- The regression test lives in its own `ComposerAreaPlaceholderTest` rather than in
  `ComposerAreaTest`. It only needs the predicate, not a real window-manager focus, which keeps it
  stable under Xvfb and avoids the focus flakes already tracked in T9.
- The planned pixel-paint assertion was dropped: painting an `RSyntaxTextArea` requires a real
  peer and creating a second visible frame in the same surefire JVM made the existing
  `ComposerAreaTest` focus/popup tests flaky. The predicate is now the whole visibility rule, so a
  plain unit test covers it without window side effects.

## Gate

| Run | Result |
| --- | --- |
| `mvn -B -ntp install` (baseline before change, whole reactor) | **BUILD SUCCESS** |
| `mvn -o -B -ntp -pl app/naru-desktop -Dtest=ComposerAreaPlaceholderTest,ComposerAreaTest,ComposerSyntaxTest,InputPaneLayoutTest test` | **28 tests, all green** |
| `mvn -o -B -ntp -pl app/naru-desktop test` | **356 tests, 0 failures, 0 errors** |
