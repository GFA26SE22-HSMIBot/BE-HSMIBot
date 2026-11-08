# C.14-B.2.3-M.3.2.1 — Scheduler Media transaction review

## Verified call graph and classification

`ScheduleWorker.poll` → transactional `ScheduleService.processDue` → `ScheduledMissionTrigger.trigger` (`REQUIRES_NEW`) → `MissionService.create` → `MissionExecutionService.start` → `advance` → `dispatchWorkflow`. `CaptureMediaHandler`, `AnalyzeVisionHandler` and `PatrolZoneHandler` look up Media by MissionEvent first, then create missing rows. Thus an ID selected by a handler can be **EXISTING** or **CREATED_IN_CURRENT_TRANSACTION**; neither filename, status, numeric ID nor the fact that Scheduler invoked the code proves creation provenance. MQTT failures/expiry, Mission cancellation and workflow completion can reach `finish` → `cancelOutstanding` → `releaseReservedMedia`.

For EXISTING Media the required protocol remains read snapshot outside the write transaction → sorted complete mutex set → lock Schedule/Mission/Media/MissionEvent/intent/operation in an agreed global order → revalidate. The current Scheduler does not implement this coordinator/worker boundary; a `REQUIRES_NEW` trigger while the Schedule transaction holds locks cannot retroactively obtain the complete mutex set before that outer write transaction.

For CREATED_IN_CURRENT_TRANSACTION, PostgreSQL MVCC can keep the row invisible to independent transactions until commit, but invisibility alone does not prove provenance to a worker. A possible implementation is a transaction-bound, non-forgeable creation registry integrated into the repository creation path: accept only genuinely new transient entities, associate their generated IDs with the actual transaction, handle transaction suspension/resumption and nested/rollback semantics, clear on completion, and verify ownership and absence of publication before mutation. It must not accept caller-supplied IDs or leak registrations to a subsequent/restarted transaction. This is a design candidate, not an implemented or verified exception to the current guard.

For a mixed set, the coordinator must acquire every EXISTING ID before the write transaction; only transaction-proven new IDs may take a separately reviewed path inside it. If discovery changes while waiting or an ID cannot be classified with proof, roll back, release all mutexes and retry from a fresh snapshot with a bounded policy. Never acquire an additional existing Media mutex inside the transaction.

## Scheduler reliability

The current Schedule/Mission creation+start boundary must not be split without crash-safe durable dispatch and idempotent occurrence identity. Otherwise a crash between commit and start can leave a QUEUED Mission and retain Robot occupancy. The earlier scheduler trigger contract is not yet closed. The production guard therefore remains fail-closed for new Media without mutex; this can roll back a Scheduler trigger. No Scheduler source or guard exception was introduced in this review.

## Verification and remaining work

PASS: on 2026-11-04 the isolated PostgreSQL test `uncommittedMediaIsInvisibleAndCleanupWithoutMutexStillRollsBack` created and flushed a new Media in one transaction, checked visibility from a different connection and tried the real cleanup worker with no mutex; the row was invisible and the transaction rolled back. One test ran, zero failures/errors/skips. This is a controlled test of transaction visibility and the existing guard, not proof that any caller can safely classify IDs or that Scheduler is integrated.

Existing integration evidence covers Mission cleanup versus finalizer/delete/retention and Face-analysis versus finalizer/retention; it does not exercise the Scheduler as a competing service. Required tests still include Scheduler versus cleanup/finalizer/delete/retention, a mixed existing/new set, registry isolation over `REQUIRES_NEW`, savepoints, rollback, concurrency, crash and lock order. Final C.14-B.2 review and full regression remain outstanding.

**Verdict: INCOMPLETE.** Keep M.3.1/M.3 open and do not start C.14-B.3.
