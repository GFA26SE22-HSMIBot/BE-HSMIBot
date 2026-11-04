# C.14-B.2.3-M.3.2.2 — Mixed Media provenance

## Current implementation and gap

`ScheduleService.processDue` locks Schedule rows in a transaction and invokes `ScheduledMissionTrigger.trigger` using `REQUIRES_NEW`. `MissionService.create` may return an existing Mission for `(robot, requester, requestKey)`. Capture, person-evidence and patrol handlers query existing Media by MissionEvent before creating missing rows. The current cleanup worker requires mutexes for all referenced IDs and has no transaction-bound creation proof. Therefore new rows currently fail closed rather than receive an exception to that requirement.

The current code does not discover an existing Mission's complete Media set before the outer Schedule write transaction. The candidate set must include command payload references and handler-reusable MissionEvent rows, not just currently published objects; take distinct ID mutexes in ascending order and revalidate the complete Schedule/occurrence/Mission/step/event/Media/intent/operation snapshot under the worker transaction. Unknown existing IDs must cause rollback, unlock and bounded rediscovery. A retry cannot safely use an updated `nextRunAt` as the immutable occurrence key.

## Candidate proof protocol, not implemented

Only the internal row-creation path may register an entity that was transient immediately before insertion. A registration must bind the entity and generated ID to the *actual transaction*, not merely the current thread or ID. It must be unavailable while that transaction is suspended by `REQUIRES_NEW`, be invalidated on completion or rollback, reject existing/merged/detached rows, and handle or reject nested/savepoint transactions. A worker verifies the registration, current persistence context and event ownership before modifying a newly created row; a registration never authorizes filesystem I/O. Publish and external effects must wait until commit. In a mixed set, every existing ID still requires an already-held mutex and full state revalidation.

Spring transaction synchronization/resource lifecycle, including suspend/resume and rollback, must be implemented and tested explicitly; a ThreadLocal or a set of IDs alone is not proof. PostgreSQL's visibility rules are necessary but insufficient evidence that an object belongs to the current transaction.

## Scheduler boundary

Creating and starting a Mission must remain atomic in this phase. Merely committing a new Mission before start introduces a crash window that can leave it QUEUED and the Robot reserved. The coordinator must not begin its write transaction before acquiring all existing Media mutexes; restructuring the existing outer Schedule transaction requires an occurrence identity and retry strategy that preserve the atomic creation/start constraint and do not hold Schedule locks across discovery. The previous durable trigger review is not complete. No runtime exception or bypass has been added here.

## Evidence and status

PASS: two PostgreSQL tests ran on 2026-11-04 with zero failures/errors/skips. They exercise a flushed uncommitted Media from a separate connection and from a same-thread `REQUIRES_NEW` transaction, with rollback verified. An initial test compile failed because of an ambiguous AssertJ overload; it was corrected before the passing run. These observations do not prove provenance has been implemented. Scheduler integration, all three handler tests, mixed-set, rollback/savepoint and Scheduler races with cleanup/finalizer/delete/retention are still required. No scheduler or worker code was changed for this review.

**Status: INCOMPLETE.** Do not close M.3 or begin C.14-B.3.
