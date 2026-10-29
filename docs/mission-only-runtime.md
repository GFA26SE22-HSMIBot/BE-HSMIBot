> Scope correction: implementation changes are retained in BE only. All edits made by this task to FE-Web-HSMIBot and HSMIBot were reverted after the owner clarified team responsibilities; mobile was never modified. MQTT v2 schema in this BE repo is a handoff contract, not an already synchronized Robot implementation. The current web/robot sources still require their maintainers to adapt the removed APIs, workflowId request and v2 wire contract before end-to-end deployment. Web/robot test results below describe the reverted candidate, not the current external repositories.

# Mission-only runtime — 2026-10-28

This is the current implementation contract. Earlier C4/C7/C8, workflow-library and execution documents describe the retired v39 architecture and are historical evidence only.

## Scope

One House owns one Map and multiple house-specific Workflows. A manual or scheduled invocation creates one Mission, with an immutable workflow snapshot and MissionTask/MissionStep rows. There is no second WorkflowRun aggregate. ACTIVE House members may invoke an ACTIVE Workflow of that House; OWNER controls House Missions, MEMBER controls their own. ADMIN remains platform-only. AwayMode, sensor thresholds, platform settings, account reauthentication and security audit remain.

37 JPA tables remain active. Removed functionality: shared workflow library/version/binding, ownership transfer/recovery, browser push subscriptions/delivery, separate execution/status journals, reservation/dispatch tables, cleanup queues and schedule outbox. Historical records are retained outside the application search path, not deleted.

## HTTP

- POST `/api/houses/{houseId}/missions`: required `robotId`, `workflowId`, `name`, `type`; optional priority and MANUAL trigger. The Workflow determines effective mission type. Coordinate overrides are rejected. Existing Idempotency-Key is scoped to robot and account.
- POST `/api/missions/{id}/start`: starts the existing Mission. MQTT executes exactly one enabled step: CONDITION/WAIT with integer duration_seconds=1, or NAVIGATE/MOVE_TO_POINT. Other actions return MQTT_SLICE_UNSUPPORTED before dispatch. MQTT disabled/unconfigured returns ROBOT_EXECUTION_UNAVAILABLE.
- MOVE_TO_POINT additionally requires `MQTT_NAVIGATION_ENABLED=true` and a reviewed `MQTT_NAVIGATION_AUTHORITY_UNTIL` at most 24 h ahead (else 409 NAVIGATION_DISABLED). Backend resolves the snapshot's `endpointKey` on the House's READY Map into an absolute map pose `{x,y,yaw}`, requests `max_speed ≤ 0.2` (default 0.1) and `timeout_seconds` 1..120. A dedicated 50 ms lease, holding one PostgreSQL advisory-lock session, republishes the identical frozen COMMAND with MQTT 5 expiry 1 s; the Robot stops when renewals stop. Lease loss fences the Mission RECONCILING until genuine Robot evidence.
- POST `/api/houses/{houseId}/robots` (OWNER) registers a robot (OFFLINE, attached to the House's READY Map); GET `/api/houses/{houseId}/robots` lists them. GET `/api/robots/{id}/status` and `/api/houses/{houseId}/robots/status` return display-only online/pose/battery/navigation state from MQTT telemetry.
- GET `/api/missions/{id}` and `/execution`: current Mission, task/step snapshots, outputs, errors and context. House HISTORY policy applies to reads.
- POST `/api/missions/{id}/cancel`: unsent work cancels locally. Sent work becomes CANCEL_REQUESTED and retains robot occupancy until genuine terminal evidence. For navigation, cancel stops the lease before taking DB locks and, after commit, publishes CANCEL (every 500 ms for at most 10 s). The Robot answers FAILED/`CANCELED_BY_BACKEND`, which becomes CANCELLED; any other failure stays FAILED. Successful final-step completion can win the cancellation race.
- Pause/resume remain explicitly unsupported. Removed: workflow-runs, workflow-library/binding, ownership and Web Push routes, Mission `/history` and `/execution/history`. Completed Missions/steps and MissionEvents remain readable; historical audit tables are in the archive.

## MQTT v2

Shared schema: `docs/mqtt-v2.schema.json`, byte-identical to Robot `robot_mqtt_gateway/schema/mqtt-v2.schema.json` and `docs/contracts/mqtt-v2/mqtt-v2.schema.json`. The Robot side of v2 is on HSMIBot branch `feat/mqtt-v2`; the Broker runs on the VPS at `ssl://hsmibot-vps.tailefcec3.ts.net:8883` (Tailscale only), so `MQTT_URI` uses that name with `MQTT_TOPIC_PREFIX=hsmibot/v2/robots/hsmibot`.

Messages use schemaVersion=2, commandId + missionId + missionStepId. Default topics start `hsmibot/v2/robots/hsmibot/`. COMMAND, COMMAND_ACK, STEP_RESULT and RESULT_ACK are QoS1/nonretained. CANCEL (`cancels`, Backend → Robot, QoS1, expiry 10 s) carries only the common identity. TELEMETRY (`telemetry`, a separate write-only `hsmibot-robot-telemetry` principal, QoS0, expiry 5 s) carries bootId/sequence/sentAt plus nullable pose, batteryMillivolts and navigation; it never grants execution authority. See `deploy/mqtt/acl.example` for the three-principal ACL. Broker principal ACLs must be configured for v2 before enabling; existing private credentials/configuration are not changed. Use a new v2 journal namespace/state directory; do not reuse or erase v1 execution evidence.

Gateway commands/messages reference MissionStep. Lock order is House → Robot → Mission → Command. Command/result hashes prevent conflicting replays; genuine duplicate results are acknowledged without rewriting outcomes. RESULT_ACK remains after the transaction commits via the existing inbound transport. Expired dispatched commands enter RECONCILING; a matching terminal result may resolve them. There is no blind resend under a fresh command ID.

Historical C7/C8 harness entrypoints are disabled. Their test sources are preserved in `src/legacy-test/java`, outside Maven's active test tree because they require deleted v1 runtime types. They are not passing v2 evidence. The Mission and robot gateway suites replace the affected execution coverage; hardware, broker and production E2E are not claimed.

## Schedules

Schedule selects workflowId directly. A due occurrence invokes Mission creation/start using a stable schedule occurrence key, writes mission_id to schedule_execution and reports TRIGGERED. This is admission/start success, not patrol completion. Read Mission for the final robot outcome. Mission admission/start occurs in an independent transaction so a rejected attempt does not leave a queued Mission behind. The outer transaction associates it with the Schedule; idempotency recovers a crash between commits. Single Backend scheduler instance remains the deployment assumption.

## File deletion

Face deletion first commits DELETING, hides the image and disables a profile with no remaining usable image. It deletes the file synchronously, then removes metadata. A storage failure returns 503 FACE_STORAGE_UNAVAILABLE; repeat the same DELETE to retry. No background cleanup queue remains.

Map deletion retains dependency checks. File deletion occurs after DB commit. If storage deletion fails, the log identifies the bundle for manual cleanup; the deleted DB record is not recreated. Failed upload rollback may leave an orphan when storage is unavailable; no automatic orphan scan is promised.

## Migration and rollout

V1–V39 SQL is unchanged. V40 has NOT been applied to any project database by this task.

1. Back up and test restore; inspect exact DB, schema, Flyway history/checksums and owner consistency on a staging clone. Existing historical V18 empty-schema prerequisite still applies; do not repair or rewrite history to hide it.
2. Stop old Backend/scheduler/gateway writers. Reconcile all active/uncertain Mission/WorkflowRun/commands using genuine robot evidence. Complete pending file cleanup. Migration refuses active or uncertain data rather than cancelling it or inventing results.
3. V40 moves 19 retired tables plus the two old gateway tables into `<application_schema>_legacy_v39`. Terminal v1 runs remain there with their original FKs. They are NOT silently converted into new Mission rows; their workflow snapshots/outcomes cannot safely be inferred. Keep that schema outside search_path.
4. Existing Mission rows, snapshots and legacy binding/execution identifiers remain. Schedule binding references are resolved to their existing workflow; legacy IDs are retained as unmapped columns. Old schedule occurrence links remain `legacy_workflow_run_id`. All schedules are paused for explicit review before re-enabling on the new transport.
5. New gateway tables reference MissionStep. Command IDs start strictly above archived command IDs. A partial unique Mission index prevents two QUEUED/active/uncertain Missions per robot. Deferred House/member triggers require exactly one ACTIVE OWNER matching owner_account_id at transaction commit.
6. Deploy BE + Robot v2 + web together, configure reviewed v2 TLS/ACL/journal namespace, verify isolated WAIT exchange, then re-enable reviewed schedules. Mobile has no binding/run/push API dependency and does not need a contract change here.

Rollback is restore of the reviewed backup plus old code/config **before admitting any new v2 execution**. Do not run old v39 code on the v40 schema. Once v2 executions exist, stop and reconcile them and prepare an explicit data-preserving rollback; moving tables back blindly is not safe.

## Verification

See the current task's final report for actual checks. `MISSION_MIGRATION_TEST_URL` is restricted by the migration test to the disposable localhost PostgreSQL port 55440; it does not read project DB_* or .env. That suite tests rejection/rollback, archival, ownership invariants and full Hibernate validation. No real robot commands are sent by the suites.

### Recorded local verification — 2026-10-28

- Maven active regression suite: 143 executed tests passed. PostgreSQL V40 migration/archival/invariant/Hibernate validation: one additional test passed on disposable PostgreSQL 18.6, localhost port 55440. Aggregate current reports: 144 executed, zero failures/errors; 96 other opt-in PostgreSQL tests not executed. Historical v1 sources in src/legacy-test are not counted as passes/skips.
- Robot MQTT package plus ROS-free operator fixture: 173 tests passed, with 215 subtests. Fake ROS lifecycle fixtures were made independent of Python module-parent lookup and process umask; no production ROS behavior was mocked into acceptance evidence.
- Web TypeScript and Vite production build passed. Existing large-bundle warning remains.
- V1–V39 migration SQL is unchanged. No project DB, broker, Pi service, motor or hardware operation was performed. V40 was run only on the disposable test cluster, which was stopped after verification.
