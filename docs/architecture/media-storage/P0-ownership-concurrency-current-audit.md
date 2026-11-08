# Media ownership concurrency: audit of current code

Date: 2026-11-08. Scope: the current working tree, including uncommitted changes;
no deployed database or production role was inspected. This is an audit and
regression record, not a claim that P0 is closed.

## Current conclusion

**P0 remains open.** `MediaUploadAdmission.admitLocked` locks the Media row and
reads the ownership graph, but its Event/Mission/Robot/House/Alert reads are
not held through admission and are not protected after admission commits.
`MediaOperationLock` is process-local, so it cannot constrain direct SQL or
another process. An application-only check or an Event row lock held only until
admission commits cannot keep the graph unchanged throughout an upload.

The existing disposable PostgreSQL characterization tests in
`PostgresMqttMediaPolicyIntegrationTest` deliberately exercise two violations:

* `ownershipMutationAfterAdmissionReadCurrentlyCommitsStaleReservation` pauses
  the admission transaction at insertion and changes Event ownership before
  admission completes. The test currently expects the unsafe outcome.
* `committedReceivingCurrentlyDoesNotFenceEventOrRobotOwnershipWriters` changes
  Event and Robot ownership while an operation is already RECEIVING/HELD. The
  test currently expects these writes to succeed.
* `admissionReadsCommittedOwnershipAfterWaitingForMediaMutex` covers only a
  writer-first case within one process, not an external-writer fence.

These tests must be replaced or complemented with positive safety assertions
only once a shared, enforceable protocol exists. They are not evidence of safety.

## Writer and lock observations

| Area | Source observation | Shared protocol status |
| --- | --- | --- |
| Flyway | V45 `mission_source_v40` makes Mission robot/source immutable on UPDATE; it is not a guard for Event, Robot house or Alert links during Media operations. Existing owner checks on House/HouseMember include deferred triggers. | No Media-operation-wide guard. Applied migrations must remain immutable; any guard requires an additive migration and compatibility plan. |
| Media repository/admission | `MediaRepository.lockById` uses PESSIMISTIC_WRITE on Media; admission reads ownership through `MediaOwnershipValidator` and writes operation/quota records. | Ownership rows and external writers are not serialized with admission. |
| Upload/finalize/recovery | Durable upload rechecks current ownership before publication/finalize; recovery reconciles operation states. | The checks do not establish an immutable authorized ownership snapshot or fence changes between checks or after commit. |
| MQTT/mission cleanup | `MqttMediaCoordinator` discovers Media, holds process mutexes, locks Mission/Media/Event and checks unresolved operations; cleanup has a related process-mutex/row-lock path. | This is not the same ordering and database boundary as admission or arbitrary SQL; mutex does not cross processes. |
| Mission/Event/Media creation | `MissionService`, `MissionExecutionService`, `StepChecks`, `CaptureMediaHandler`, `AnalyzeVisionHandler`, `PatrolZoneHandler` and `MediaService` create relationships. | New identity IDs and concurrent insert/phantom reachability require an explicit protocol. |
| Robot/Alert/House writers | `RobotService`, `AlertDistributionService`, House services and SQL migration paths create or affect relationships. Raw SQL can update ownership fields without acquiring the process mutex. | No verified enforcement for all runtime and indirect/cascade paths. Static source search is not a full runtime privilege audit. |
| Scheduler | `ScheduleService.processDue` calls `ScheduledMissionTrigger.trigger`, which is `REQUIRES_NEW`; an outer transaction can retain schedule locks while the inner transaction operates. | A new common lock must be acquired at a safe boundary on both paths; adding it inside the inner transaction without graph analysis may introduce cycles. |

## Required acceptance before enabling a claim of safety

1. Inventory every actual UPDATE/DELETE/INSERT and indirect SQL writer, FK and
   trigger on the deployed-compatible schema; record transaction propagation,
   held locks, role ownership/grants and how new Media rows enter the protocol.
2. Specify one lock/serialization order and database-enforced mutation boundary
   shared by admission, finalization, recovery, delete, MQTT, scheduler and all
   permitted ownership writers. Validate discovery again after waiting. A guard
   must also reject/defer ownership change while a committed operation remains
   unresolved; a transaction-scoped lock alone ends too early.
3. Run PostgreSQL tests with independent connections for both admission-first
   and writer-first ordering, including Event->Mission/Step, Robot->House,
   Alert->House/Event and Media associations; check that invalid changes cannot
   commit during RECEIVING/PREPARED/ambiguous publish, quota and object evidence
   remain correct, and unrelated Houses do not get unnecessarily blocked.
4. Exercise app paths, actual runtime role/direct SQL restrictions, scheduler,
   MQTT, recovery, delete and cascades, including rollback, deadlock and lock
   timeout. Distinguish `40P01`, `55P03` and `40001`; preserve evidence when the
   commit or filesystem outcome is uncertain.

See `P0.3-ownership-lock-implementation-sequence.md` and
`PR1-C.14-C.1.2-ownership-writer-audit.md` for prior probes and constraints.
Historical statements in those documents can predate the current HTTP wiring;
use current source and tests for present behavior.

## PostgreSQL recheck (2026-11-08)

On a newly created loopback-only PostgreSQL 16 container and a separate copy of
this working tree, the three tests above ran with 3 tests, 0 failures, 0 errors,
0 skips. Two are characterization tests which assert the unsafe writes succeed:
Event ownership changed after admission read, and Event/Robot links changed
while RECEIVING/HELD. The writer-first test rejected the inconsistent association
with `MEDIA_ASSOCIATION_INVALID`. Therefore this result reproduces the P0 gap;
it is not a passing safety gate. Mockito storage was used and the tests do not
prove filesystem, deployment-role, cross-process or full scheduler behavior.
The first recheck hit an existing fixture collision with startup recovery's
quota account; the three fixtures now tolerate the already-initialized account.
The writer-first assertion was updated for the current validation error code.
