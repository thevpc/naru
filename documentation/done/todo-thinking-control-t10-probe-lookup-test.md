# T10 Autodetection-complete test for the single lookup — done

Moved out of `todo/todo-thinking-control.md` on 2026-12-25.

## The question the item asked

> v2 proves the resolver and UI lookup return the same capability after a model switch with a
> registration. Add a dedicated test for "same object after a background probe completes", a
> cached case that does not probe, and no duplicate warning across the two events.

## Shipped

- Added a cached-capability test (`aCachedCapabilityPublishesOnceWithoutCallingTheProbe`):
  a provider pre-populated in its capability cache publishes one immediate resolution event,
  makes zero `getProtocol` probe calls, and the event's thinking/reasoning/default fields match
  the next lookup.
- Added a probe test (`aProbeCapabilityPublishesAnEventTheNextLookupAndResolverUse`):
  an uncached provider yields the pending event then the probed resolution event; the stub
  provider caches the capability in `getProtocol`, so the next `lookup(..., false)` returns that
  capability (`cached == true`) with matching thinking/reasoning/default fields, the next
  resolution's effective request matches the event's `effective`, one probe occurred, even
  `lookup(..., true)` does not probe again, and the coercion warning appears in exactly one of
  the two events.
- Added a test-local `StubCachedProvider` / capability fixture (no production change was needed).

## Gate

| Run | Result |
| --- | --- |
| `mvn -o -B -ntp -pl test/naru-agent-test -Dtest=NaruThinkingSettingsTest test` | **28 tests, all green** |
| `mvn -o -B -ntp install` (full reactor, offline) | **BUILD SUCCESS** |
