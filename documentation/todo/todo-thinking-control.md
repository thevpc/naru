# Thinking control — follow-ups (all closed)

Companion to `../thinking-control-mapping.md` (the shipped v2 design, grammar,
preset matrix and verification date). All follow-up items **T1–T13** are complete
and moved to `../done/`; there are no open items in this list.

Working rules for whoever picks an item up:

- Preserve the public contract: users/routines/config/persistence only ever see
  the portable setting (`default|off|auto|minimal..max|budget:<n>|native:...`).
  Capability stays adapter-internal.
- Keep exactly one resolution path (`NaruThinkingResolver`) and one capability
  lookup (`NaruThinkingSupport.lookup`/`capabilityFor`). Do not add a second
  lookup in a UI or directive.
- Keep the build green after each step, with the same commands used by v2:
  `mvn -q -Dmaven.test.skip=true install`, then the module tests, then
  `mvn -q -pl test/naru-agent-test test`.
- Provider facts must come with a source URL and a verification date in the
  mapping doc. If it cannot be verified, send nothing and mark it unverified.
- No compatibility shims unless the item explicitly says so.

---
