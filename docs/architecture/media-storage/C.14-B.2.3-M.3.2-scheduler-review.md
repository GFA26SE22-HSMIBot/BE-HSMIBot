# C.14-B.2.3-M.3.2 — Scheduler Media lock integration

## Call graph and current behavior

`ScheduleWorker.poll` → `ScheduleService.processDue` (transaction locking due Schedule rows) → `ScheduledMissionTrigger.trigger` (`REQUIRES_NEW`) → `MissionService.create` → `MissionExecutionService.start` → `advance` → `dispatchWorkflow`. Robot step handlers create new MissionEvent and Media rows while preparing commands. `finish` → `cancelOutstanding` → `MissionMediaCleanupWorker.release` can subsequently try to mutate those Media in the same transaction. Existing retries can also return a previously created Mission by request key; therefore the set is not universally empty.

The Media IDs created in that transaction do not exist when an outside coordinator would need to obtain mutexes. The cleanup worker currently rejects missing mutexes, so that path rolls back instead of silently bypassing the guard. No Scheduler production change is made in this review. A safe coordinator/worker split must account for atomic occurrence identity, a durable dispatch record, idempotent retry, the Robot reservation and crash after Mission commit. The separate scheduler trigger contract remains blocked and Robot duplicate START safety has not been verified. Committing Mission creation and then invoking start without durable dispatch could strand a QUEUED Mission or hold a Robot reservation; it is not a safe substitute.

## Concurrency tests

PostgreSQL tests exercise Mission cancellation against retention, and Face-analysis against retention and the real upload finalizer. The finalizer scenario inserts a synthetic PREPARED operation and reservation; filesystem inspection and AI are mocks. Retention is a real service and checks eligibility after acquiring its mutex. These tests are not evidence of Scheduler compliance, durable dispatch or live filesystem behavior.

On 2026-11-04 the targeted regression selection passed 86 tests (zero failures, errors or skips). After adding an assertion that Face evidence was actually in the first retention candidate page, the amended PostgreSQL test was rerun separately and passed. The 86-test run preceded that test-only assertion. The complete project test suite was not run.

## Verdict

**INCOMPLETE — M.3.1/M.3 remain open.** Implement Scheduler coordination only after a recovery-capable Mission/occurrence dispatch boundary is established; then test existing and newly created Media, snapshot changes, rollback/retry and crash recovery. The required Scheduler-versus-cleanup test and durable dispatch evidence are not yet available. Do not proceed to C.14-B.3 on this evidence.
