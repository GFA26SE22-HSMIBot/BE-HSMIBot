# C.14-B.2.3-M.2.4-A — Media ownership review

## Scope and decision

For Robot workflow evidence, a Media is reserved for the single MissionStep referenced by its MissionEvent; it is not a shared cross-Mission workflow input. This is a workflow-mutation rule, not a ban on authorized House members viewing evidence or on Alert/Media associations. A command referring to an existing Media owned by another step or Mission is a conflict and must not mutate either workflow or Media. Missing historical metadata may still be acknowledged only where existing duplicate-receipt logic permits; absence must never authorize a new effect.

## Source and database evidence

`CaptureMediaHandler`, `AnalyzeVisionHandler` and `PatrolZoneHandler` create Media tied to step-specific MissionEvents; `StepChecks.event` sets Mission, step and Robot. `MqttCommandService.requireStepMedia` previously checked step ownership for successful capture/evidence results. V1 foreign keys establish Media → MissionEvent and MissionEvent → MissionStep, and V45 enforces GatewayCommand's step/Robot association and command identity immutability. These independent FKs do not constitute a database constraint proving that arbitrary IDs embedded in a command payload belong to that command's MissionStep. General Media/Alert access and House authorization are separate concerns; this review does not claim all Media belongs to a workflow.

Before this change, failure/unused-evidence cleanup could use reserved IDs from command payload without rechecking ownership. `MqttMediaCoordinator` now checks every existing referenced Media's event Mission and MissionStep after acquiring the complete mutex set and Media rows, before executing MQTT work. Cross-owner references return `MQTT_MEDIA_OWNERSHIP_MISMATCH`; no metadata, command or receipt is intentionally written. This protection is scoped to MQTT coordinator entry points; direct Mission cleanup and face-analysis entry points have not yet been brought under the complete shared protocol. No new schema constraint was added.

## Verification matrix

| Scenario | Evidence / status |
|---|---|
| Valid same-step Robot capture and evidence | PASS: targeted Mission integration regressions on H2, included in the 55-test run on 2026-11-04. |
| Cross-Mission reference | PASS: two real Mission workflows compete on PostgreSQL; the second waits for the first's mutex, then rejects the foreign reference before Media, command or receipt mutation. A contract spy injects that reference; this does not prove the database rejects arbitrary persisted foreign IDs. Mutex reacquisition succeeds after the exception. |
| Reverse discovery ordering | PASS: PostgreSQL test runs real MQTT prepare and receive for one Mission with the same Media set; spy reverses discovery input for one entry point. The second waits outside its write transaction. It is not two independent Missions sharing Media. |
| Snapshot/operation change while mutex held | NOT RERUN in this targeted run: existing PostgreSQL generation/token test is separate from the cross-owner test. |
| Rollback and deadlock | NOT RERUN in this targeted run: existing tests cover injected rollback, `40P01` and `55P03`; synthetic inverse row locking is not evidence every real workflow writer respects lock ordering. The new cross-owner exception does prove mutex reacquisition for that path. |
| Mission API/scheduler cleanup and face analysis | NOT VERIFIED: shared mutex and ownership enforcement are incomplete. |

## Verdict

**INCOMPLETE — do not close C.14-B.2.** The targeted Maven run passed 55 tests (2 PostgreSQL integration tests and 53 H2/unit tests), with no failures, errors or skips. Further work must cover cross-owner references through every Media-writing entry point, generation/operation fencing, and integrated concurrency with Mission cleanup and face analysis before a global no-deadlock or ownership claim. Event ownership relations themselves are not protected by an explicit MissionEvent row lock; their concurrent mutation requires separate analysis. Do not modify historical rows to satisfy this rule.
