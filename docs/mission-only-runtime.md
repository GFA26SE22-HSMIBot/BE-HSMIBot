> Scope correction: implementation changes are retained in BE only. All edits made by this task to FE-Web-HSMIBot and HSMIBot were reverted after the owner clarified team responsibilities; mobile was never modified. MQTT v2 schema in this BE repo is a handoff contract, not an already synchronized Robot implementation. The current web/robot sources still require their maintainers to adapt the removed APIs, workflowId request and v2 wire contract before end-to-end deployment. Web/robot test results below describe the reverted candidate, not the current external repositories.

# Mission-only runtime — 2026-10-28

> **Simple dispatch (2026-11-01, branch `refactor/simple-mission`).** The Backend sends a Mission's Robot steps together in one MQTT `WORKFLOW` message (the per-step COMMANDs, in order, up to the next CHECK_IF); the Robot queues and runs them one at a time and reports each STEP_RESULT. The 50 ms navigation lease is removed: MOVE_TO_POINT is sent once and the Robot bounds it by `timeout_seconds`. Sync Now is no longer required to navigate: the Backend resolves `endpointKey` from its database and the Robot only checks that the goal is a FREE cell of the official map. The bullets below are updated accordingly.

This is the current implementation contract. Earlier C4/C7/C8, workflow-library and execution documents describe the retired v39 architecture and are historical evidence only.

## Scope

One House owns one Map and multiple house-specific Workflows. A manual or scheduled invocation creates one Mission, with an immutable workflow snapshot and MissionTask/MissionStep rows. There is no second WorkflowRun aggregate. ACTIVE House members may invoke an ACTIVE Workflow of that House; OWNER controls House Missions, MEMBER controls their own. ADMIN remains platform-only. AwayMode, sensor thresholds, platform settings, account reauthentication and security audit remain.

37 JPA tables remain active. Removed functionality: shared workflow library/version/binding, ownership transfer/recovery, browser push subscriptions/delivery, separate execution/status journals, reservation/dispatch tables, cleanup queues and schedule outbox. Historical records are retained outside the application search path, not deleted.

## Mission Endpoint Tracking and Mission Zone History

The frozen Mission Route Plan associates each navigation target with its MissionStep, Endpoint ID and assigned Zone ID. The route progress exposes the 1-based Mission step index and the Endpoint and Zone IDs for steps with one Endpoint. A multi-Endpoint patrol keeps its ordered targets in the plan.

Mission Endpoint Tracking separates the current destination from the most recently completed Endpoint. A successful step result confirms the final Endpoint at the recorded completion time. Subsequent travel keeps the previous confirmed Zone, and consecutive confirmations in the same Zone appear as one entry in Mission Zone History. A completed destination without a Zone clears the confirmation. A patrol step has one result timestamp, so it confirms only the final Endpoint, including the first Endpoint if the step returned there.

The Alert Location Resolver first uses a verified position from capture time. When no position or observed Zone is available, it can use the last confirmed Endpoint in the same Mission and on the same map. The completion must precede the observation and fall within the configured Zone history window. The alert stores the Endpoint's Zone as an estimate. The estimate does not supply robot coordinates.

## HTTP

- POST `/api/houses/{houseId}/missions`: required `robotId`, `workflowId`, `name`, `type`; optional priority and MANUAL trigger. The Workflow determines effective mission type. Coordinate overrides are rejected. Existing Idempotency-Key is scoped to robot and account.
- POST `/api/missions/{id}/start`: validates every enabled step with its execution handler before anything runs, then executes the steps sequentially (Task order, then Step order). A step without a handler returns 409 WORKFLOW_ACTION_NOT_EXECUTABLE and an invalid config 409 WORKFLOW_STATIC_CONFIG_INVALID; the Mission stays QUEUED. Robot steps need MQTT for this robot (else 503 ROBOT_EXECUTION_UNAVAILABLE); backend-only Missions run without MQTT. See "Multi-step execution" below.
- MOVE_TO_POINT additionally requires `MQTT_NAVIGATION_ENABLED=true` (else 409 NAVIGATION_DISABLED); there is no expiring authority deadline to renew. Backend resolves `endpointKey` on the House's READY Map (database, ACTIVE Endpoint; no Sync Now needed) into an absolute map pose `{x,y,yaw}` at start, requests `max_speed ≤ 0.2` (default 0.1) and `timeout_seconds` 1..120. The command is sent once inside the WORKFLOW message; the Robot ends it at its own timeout (`NAVIGATION_EXECUTION_TIMEOUT`) and renews only its local motor lease meanwhile.
- POST `/api/houses/{houseId}/robots` (OWNER) registers a robot (OFFLINE, attached to the House's READY Map); GET `/api/houses/{houseId}/robots` lists them. GET `/api/robots/{id}/status` and `/api/houses/{houseId}/robots/status` return display-only online/pose/battery/navigation state from MQTT telemetry.
- GET `/api/missions/{id}` and `/execution`: current Mission, task/step snapshots, outputs, errors and context. House HISTORY policy applies to reads.
- GET `/api/missions/{id}/route-plan`: route, execution progress and `progress.endpointTracking`, including current step and Endpoint, last completed Endpoint, confirmed Zone timestamp and Zone history. House HISTORY policy applies to reads.
- POST `/api/missions/{id}/cancel`: unsent work cancels locally. Sent work becomes CANCEL_REQUESTED and retains robot occupancy until genuine terminal evidence. After commit it publishes CANCEL for every sent, unfinished command of the Mission (every 500 ms for at most 10 s), so the running step stops and the queued ones never start. The Robot answers FAILED/`CANCELED_BY_BACKEND`, which becomes CANCELLED; any other failure stays FAILED. Successful final-step completion can win the cancellation race.
- Pause/resume remain explicitly unsupported. Removed: workflow-runs, workflow-library/binding, ownership and Web Push routes, Mission `/history` and `/execution/history`. Completed Missions/steps and MissionEvents remain readable; historical audit tables are in the archive.

## Multi-step execution

Installed handlers (`mission/execution/*Handler`) are the single source of executability: `/api/step-types` and `/api/workflow-capabilities` report `executable` from them, owners come from `CapabilityRegistry`, and Workflow activation uses the same handler validation for every non-NAVIGATE step.

| StepType / Action | Owner | Static config (camelCase, as written by FE and seeds) |
| --- | --- | --- |
| CONDITION / WAIT | ROBOT | `duration_seconds` or `durationSeconds`, integer 1 |
| NAVIGATE / MOVE_TO_POINT | ROBOT | `endpointKey`, optional `maxSpeed` (capped at 0.2), timeoutSeconds 1..120 |
| SENSE_AND_DETECT / READ_ENVIRONMENT | ROBOT | `sensors` (unique subset of SMOKE, TEMPERATURE, HUMIDITY, AIR_QUALITY), optional `durationSeconds` 1..60, `sampleIntervalMs` 100..10000 (default 500); raw ADC/DHT22 values |
| SENSE_AND_DETECT / ANALYZE_VISION | ROBOT | `mode` (PERSON_DETECTION, FACE_DETECTION, FACE_RECOGNITION, MOTION), optional `minConfidence` 0..1 (detection modes only), `maxAgeSeconds` 1..10; Step timeout clamped to 1..30 s; PERSON_DETECTION only: optional `onDetect` BEST_SHOT evidence + Backend face recognition ([details](person-evidence-face-recognition.md)) |
| EXECUTE_ACTION / PLAY_AUDIO | ROBOT | `mode` TTS only (no verified SIREN sound yet), `content` 1..200 characters |
| EXECUTE_ACTION / CAPTURE_MEDIA | ROBOT | `mode` SNAPSHOT or VIDEO; VIDEO `durationSeconds` 1..15 (default 5); STREAM is not a Mission step |
| NOTIFY / LOG_EVENT | BACKEND | `eventType` (A-Z0-9_), `severity` (INFO, LOW, MEDIUM, HIGH, WARNING, CRITICAL), `description`, optional `title` |
| NOTIFY / PUSH_ALERT | BACKEND | `alertType`, `severity`, `message`, optional `title`, optional `recipientScope=HOUSE_MEMBERS` |
| CONDITION / CHECK_IF | BACKEND | `leftOperand`, `operator` (EQ, NE, GT, GTE, LT, LTE, IN, NOT_IN), `rightOperand`, `onTrue`, `onFalse` |

- Steps run strictly in order. At the first Robot step the Backend creates a GatewayCommand for every remaining Robot step up to the next CHECK_IF (a CHECK_IF needs the earlier results) and MqttOutbox publishes them together as one `WORKFLOW` message `{schemaVersion:2,type:"WORKFLOW",robotId,missionId,commands:[COMMAND...]}` with MQTT 5 expiry 1 s. Each queued command's `expiresAt` adds up the budgets of the steps before it. The message is resent after `retrySeconds` only until the Robot's COMMAND_ACK arrives (command status RECEIVED), never afterwards. Backend steps run inside the transaction that recorded the previous Robot result.
- A Robot step whose command can no longer be prepared when its batch is created (e.g. its Endpoint was deactivated after start) ends the batch there: the earlier steps are still sent, and the step fails with the handler's message when it is reached, like any failed step. The Robot result that led to the batch is always committed and acknowledged.
- The Robot runs the queued steps one at a time and stops the rest of the Mission after a failed step (`PREVIOUS_STEP_FAILED`); so `required=false` does not resume Robot steps of that WORKFLOW batch. When a Mission ends while the Robot still holds steps, the Backend sends CANCEL for them and acknowledges their late results without changing the outcome.
- LOG_EVENT writes a MissionEvent (source MISSION). PUSH_ALERT also creates an Alert with IN_APP recipients using the existing House distribution rules. Both are idempotent per MissionStep.
- CHECK_IF compares a prior output with a literal, never evaluating expressions. `leftOperand` is a dotted field searched from the latest completed output backwards, or `steps.<definitionStepId>.output.<field>`. A missing operand or mismatched types fails the step. Targets are CONTINUE, END (complete, skip the rest), FAIL, the exact name of a later step or `step:<definitionStepId>`; jumps only move forward and skipped steps become SKIPPED. An inline branch that rejoins the workflow puts its steps right after the CHECK_IF with `onTrue: CONTINUE` and `onFalse: <first step after the branch>`.
- A failed step fails the Mission and skips the remaining steps, unless its Task has `required=false`: that Task becomes FAILED, its remaining steps SKIPPED, and execution continues with the next Task. Mission context accumulates every step output.
- Cancel while a Robot step is in flight: the Robot cancels it and every queued step; the Mission ends CANCELLED once the Robot reports, unless that was the final step and it succeeded. A late result after RECONCILING settles the step but never resumes later steps.
- The navigation switch (`MQTT_NAVIGATION_ENABLED`) is checked once at start; there is no per-step arming.
- Success outputs are compact and fixed: READ_ENVIRONMENT `{sensors, sample_count, smoke, temperature, humidity, air_quality_raw}` (null when absent), ANALYZE_VISION `{mode, detected, count, max_confidence, recognition_status, person_id, unknown_person}`, PLAY_AUDIO `{mode, backend}`, CAPTURE_MEDIA `{mode, media_id, mime_type, size_bytes, duration_seconds, upload_status:"AVAILABLE"}`; CHECK_IF can branch on them (e.g. `smoke` GT 300).
- CAPTURE_MEDIA: when its WORKFLOW batch is created (not at start validation) the Backend reserves a `MEDIA_CAPTURED` Mission Event and a PENDING Media row and sends its `media_id`. The Robot uploads the JPEG/MP4/WebM to `POST /api/gateway/robots/{robotId}/media/{mediaId}/upload` (`X-Robot-Gateway-Key` = `ROBOT_GATEWAY_SHARED_SECRET`, ≤ 25 MB, Supabase Storage via `SUPABASE_URL` + `SUPABASE_SERVICE_ROLE_KEY`) and only then reports success; a result for another `media_id` is rejected. Clients view it with `GET /api/media/{id}/download-url` (signed, private bucket) or list it by `GET /api/media/event/{eventId}`.
- Capture integration (2026-10-29): SNAPSHOT execution budget is 45 s; VIDEO is requested duration + 75 s, each with an additional 15 s command transit margin. Robot HTTP retries use the same media ID/file (three attempts, 10 s snapshot / 20 s video socket timeouts, 1/2 s backoff). Backend Storage requests use a 3 s connect / 8 s response bound. Uploads serialize on the Media row in one transaction, including the bounded Storage call; this keeps lazy associations attached with `open-in-view=false`, prevents concurrent retries overwriting AVAILABLE objects, commits FAILED on a Storage error, and rolls an interrupted transaction back for retry. No schema migration is required.
- Capture success must match the reserved mode, ID, MissionStep, stored MIME and byte size, with an AVAILABLE object on Backend; the MQTT assertion alone cannot complete the Mission. Video duration is persisted rounded to the nearest second. Failed Robot capture marks non-AVAILABLE metadata FAILED; a completed upload remains readable even when cancellation wins. Download/content enforce House MEDIA policy. Temporary signed URLs are returned by the existing raw `MediaDownloadUrlResponse` (`{url,expiresAt}`); the upload response uses `{data:...}`. Do not change these runtime shapes to match historical examples.
- Robot upload configuration: `HSMIBOT_MEDIA_UPLOAD_URL` (HTTPS or tailnet HTTP origin), `HSMIBOT_MEDIA_ROBOT_ID` (same numeric ID as `MQTT_ROBOT_DATABASE_ID`), and private `HSMIBOT_ROBOT_GATEWAY_KEY_FILE` or `HSMIBOT_ROBOT_GATEWAY_KEY`. The key equals `ROBOT_GATEWAY_SHARED_SECRET`, separate from MQTT credentials; Supabase keys stay only on Backend. H.264/MP4 or VP8/WebM is required for browser playback. See Robot `ops/mqtt/CAPTURE-MEDIA.md` for setup and failure/cancellation behavior.
- PATROL_ZONE (`staticConfig {zoneKey, maxSpeed?, sensors?}`, `timeoutSeconds` 1..120 per leg): when its batch is created the Backend resolves the Endpoints assigned to the Zone (`ZoneEndpointResolver`: ACTIVE Endpoints with `endpoint.zone_id` = the Zone, by `zone_sequence_no`, 1..16; set with `PUT /api/maps/{mapId}/zones/{zoneId}/endpoints`; the polygon plays no part), reserves a `PATROL_ZONE_EVIDENCE` Mission Event with one PENDING Media per Endpoint and sends `{waypoints[{x,y,yaw,media_id}], leg_timeout_seconds, max_speed, frame_id, sensors, person}`. The Robot drives to each Endpoint in order and back to the first, samples the environment once and watches for a person at every Endpoint, uploads one BEST_SHOT JPEG where it saw one, and reports `{person_detected, stops[{smoke, temperature, humidity, air_quality_raw, person_count, media_id}]}`. Each `media_id` must be that stop's reserved, AVAILABLE image; unused reservations become FAILED. No face analysis runs on patrol images. Budget: (Endpoints + 1 leg back) × leg timeout + Endpoints × 53 s, plus 15 s transit.
- Not yet executable: DOCK, RECEIVE_COMMAND. Input/output mappings are rejected; `retryCount` is never acted on (WAIT still requires 0).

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

### Capture media verification — 2026-10-29

- `mvn -q clean verify`: 195 executed tests passed, zero failures/errors; 101 PostgreSQL opt-in tests were not run. After the final result-deduplication and documentation changes, the 28 Mission integration tests and five OpenAPI tests passed again (overlapping counts).
- Capture regression uses a real Spring/JPA transaction boundary with H2 and mocked Storage: gateway multipart upload, committed Storage failure and retry, concurrent same-ID uploads, private read policy, snapshot/video completion, result metadata mismatch and duplicate ACK after media deletion. Generated JSON/YAML and Swagger UI access pass.
- Robot: 290 portable Gateway/capture tests and 302 subtests passed, including HTTP loopback and real OpenCV encode/decode. Six unchanged Linux `/proc`/`pidfd` tests fail on macOS and were explicitly deselected from the portable run; Linux lifecycle coverage remains outstanding.
- Three MQTT v2 schema copies are byte-identical. No project database/schema, private configuration, broker, ROS process, camera or hardware was operated. Live Storage/hardware E2E remains unverified.
