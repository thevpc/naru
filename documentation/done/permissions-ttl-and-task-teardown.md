# Permissions TTL grants and task-terminated teardown — done

Completed on 2026-12-26.

- `perm.grant` accepts `ttlMs=<ms>` and schedules revocation of the installed rule
  after that delay on a daemon expiry scheduler owned by the extension. If the
  rule was replaced before the deadline, the old timer leaves the replacement in
  place. Closing the extension shuts the scheduler down.
- `NaruEvent.TASK_TERMINATED` is handled as a second teardown path for ephemeral
  `perm:spawn:<taskId>` rules using the event's source task id, in addition to
  `onTaskDeregistered`.
- Removed a duplicate `initStore(session)` call in `onSessionReloaded`.
- `NaruPermissionsEventsTest` adds TTL expiry, replacement-safety, and
  task-terminated teardown coverage (7 tests total, green).
