# C.14-B.2.3-M.3 — Integration status

## Current implementation

Mission API cancellation enters the shared MQTT Media coordinator before its write transaction. Face analysis completes under the same coordinator with the union of command-reserved Media and evidence IDs; it re-reads its analysis job after obtaining locks and classifies only evidence validated for the step. The coordinator now snapshots MissionEvent identity and ownership and takes a pessimistic MissionEvent row lock after Media rows and before intent/operation rows. Active operations still defer lifecycle mutations.

`MissionExecutionService.releaseReservedMedia` is also reachable through execution methods directly, and its own method does not enforce the mutex/ownership contract. MQTT uses the coordinator and the Mission API cancellation entry point now does too, but this is not proof that every possible caller, including scheduler and internal workflow paths, is coordinated. Scheduler trigger starts within its existing transaction. The global MissionEvent/Media lock graph and any independent MissionEvent writer also require a full review. Do not declare M.3 or C.14-B.2 complete on this evidence.

## Evidence on 2026-11-04

| Scenario | Result |
| --- | --- |
| PostgreSQL MQTT/lifecycle suite, including generation/token, 40P01 and 55P03 tests | PASS: 23 tests, 0 failures/errors/skips. |
| MissionEvent ownership changed while MQTT waits | PASS within the PostgreSQL suite; stale snapshot is retried and invalid ownership rejected. |
| Mission API cancellation waiting for a reserved Media mutex | PASS within the PostgreSQL suite. |
| Face analysis waits for reserved Media outside its evidence set | PASS: isolated PostgreSQL test. |
| Delete during face image read invalidates analysis snapshot | PASS: isolated PostgreSQL test; delete is real service, storage/AI are mocks. |
| Existing Mission and face integration regressions | PASS: 53 H2/unit tests before the final fixture-only PostgreSQL compatibility edits. |
| Mission cleanup versus real finalizer, delete and retention | NOT VERIFIED as a complete set. |
| Face analysis versus upload/finalizer and retention | NOT VERIFIED. |
| Reverse discovery, stale snapshot, rollback and deadlock for actual Mission cleanup and face-analysis entry points | NOT VERIFIED as a complete set. |

PostgreSQL was the existing disposable loopback test cluster, not Supabase or production. The first run of the PostgreSQL MQTT suite failed an overly broad storage mock assertion affected by old test fixtures; narrowing it to the protected object yielded the passing rerun. The first face runs exposed fixture compatibility and mock setup errors, subsequently corrected before the passing rerun.
