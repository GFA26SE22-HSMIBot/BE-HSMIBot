# C.14-B.2.3-M.3.1 — Mission cleanup mutex review

## Callers and contract

`releaseReservedMedia` is reached by MQTT terminal failure and expiry, and through `cancelOutstanding` from `finish` (cancel, completed/failed workflow, and workflow progression). MQTT runs under `MqttMediaCoordinator`; face analysis uses that coordinator before continuing a workflow. Public Mission cancellation now rejects an existing transaction and delegates to the coordinator; the coordinator discovers Media before transaction, takes sorted mutexes, and rechecks command, Media, MissionEvent and operation state.

`MissionMediaCleanupWorker` requires an existing transaction and all command Media mutexes, locks Media and MissionEvent rows, validates Mission/step ownership, checks intent and operation state, and confirms mutex ownership at commit. Calling cleanup without mutex now fails closed and rolls back.

## Scheduler limitation

`ScheduledMissionTrigger.trigger` still creates and starts a Mission in a `REQUIRES_NEW` transaction. Workflow preparation may create Media and then enter `finish` in the same transaction; when cleanup is needed for those new rows, their mutexes were not discovered before the transaction. The worker will reject that cleanup rather than mutate without the contract. This can roll back a scheduler trigger; scheduler behavior is not verified as compatible. Splitting scheduler creation from start safely requires the previously identified durable occurrence/dispatch contract, and must not be approximated by silently acquiring mutexes inside a transaction.

## Test evidence and outstanding cases

On 2026-11-04, seven targeted PostgreSQL integration tests passed against the final source: real Mission cancellation racing delete and upload finalization, direct cleanup rollback without mutex, cancellation waiting for a Media mutex, the MQTT MissionEvent ownership race, and two face-analysis tests (waiting for the complete reserved set and observing a concurrent deletion). A preceding targeted regression run passed 80 tests including PostgreSQL token/lock tests, but preceded the final removal of two unused injected dependencies. The tests use mock storage/AI where appropriate. Tests specifically pitting Mission cleanup against retention and face analysis against upload finalizer and retention remain required. Reverse-discovery, rollback/deadlock and stale snapshot must also be proven for all real cleanup/face entry points, not inferred from MQTT-only tests.

**Verdict: INCOMPLETE.** Fail-closed protection is present, but the scheduler path and the full required concurrency matrix have not been closed; do not declare C.14-B.2 or M.3.1 complete.
