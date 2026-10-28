> Historical v39 reference. The current implementation is [Mission-only MQTT v2](mission-only-runtime.md); these v1 activation instructions are not valid for the current code.

# Backend MQTT first vertical slice

Implemented against `origin/main` / branch base `4d3d3d94a2fcf8d2801eeb712a7a5f943f37754b`.
MQTT is disabled by default. C4 used isolated tests only. C4.1 read the existing WSS/G4 migration history
and prepared a separate MQTT PostgreSQL database; no live staging Backend, container, broker, robot or ROS was started.

## Source audit

- Java 21, Spring Boot 4.1.1, Jackson 3, Spring Data JPA; springdoc stays pinned at 3.1.1.
  MQTT uses Eclipse Paho MQTT **5** client 1.2.5, independent of Spring Integration.
- Requested runtime: `WorkflowRunService.create/start`, `WorkflowGraphService`,
  `WorkflowStateMachine`, `WorkflowRun` / `TaskRun` / `StepRun`.
  Definitions and input are persisted before dispatch; state transitions remain in the existing machine.
- `BackendStepExecutor` originally owned WAIT. The MQTT opt-in routes exactly one CONDITION/WAIT
  step with `param_in={"duration_seconds":1}` for one configured numeric robot DB ID to MQTT.
  Wire robot identity is always `hsmibot`. Other robots and preexisting HTTP commands retain their transport.
- `gateway_command` (V19) already has unique step/key, payload, status, attempts, expiry and delivery timestamps.
  It is reused as the durable command outbox. V38 adds only immutable-by-application transport selection
  (`HTTP` default for old rows, `MQTT` for new opted-in commands) and an index/CHECK.
  No V35/V36 staging changes were copied; the real V35 is a sample robot seed and V36 contains Map indexes.
- `gateway_message` (V16/V23) holds one receipt and terminal result fingerprint per MQTT command.
  Step output, context, graph aggregation, history and receipt commit atomically. The existing event outbox is for SSE,
  not robot command delivery. No second command or result table is needed.
- Separate `mission/execution/*` / `step_dispatch` (V31) is a different runtime and remains unchanged.
  This slice does not expose MQTT as a Mission/ROS execution adapter.
- `RobotGatewayController/Service` remains the HTTP gateway. Poll query excludes MQTT rows;
  HTTP ACK rejects them with `409 GATEWAY_TRANSPORT_MISMATCH`. Backend WAIT executor also excludes
  persisted MQTT commands, even after MQTT is disabled. Existing run routes were blocked by `denyAll`;
  their matcher now requires authentication. Create also checks Workflow and robot belong to the same House.
- Existing definition editor activation validates NAVIGATE only; it does not become a WAIT authoring UI.
  Use the explicit fixture below in an isolated staging database, then create new runtime rows through HTTP.
- C4.1 preserves the applied V34 admin migration and moves the colliding Flow 1 seed byte-for-byte to V39.
  See [the read-only history audit and compatibility gate](flyway-v34-c41.md). WSS/G4 has different applied
  V35/V36 and stays on its separate DB/branch. Unknown or seed-as-V34 histories require review; no repair.
  Raw empty-DB migration still has the historical V18 prerequisite; the explicit fresh-DB preparation is documented.

## Contract and trust boundary

Machine-readable shared contract: [mqtt-v1.schema.json](mqtt-v1.schema.json).
Robot implementation and ACL authority: [Robot Gateway Integration Contract](robot-gateway-mqtt-v1.md).
UTF-8 JSON, <=4096 payload bytes, schemaVersion integer 1, no extra or duplicate properties,
positive integral IDs. Use the numeric IDs returned by Backend, not invented run/step IDs.
`robotId` is the wire identity `hsmibot`, not the DB ID. Time uses RFC3339 UTC.
All four topics use QoS 1 and retain=false. MQTT commands also carry Message Expiry Interval.

Default topics:

| Direction | Topic | Message type |
| --- | --- | --- |
| Backend -> robot | `hsmibot/v1/robots/hsmibot/commands` | COMMAND |
| Robot -> Backend | `hsmibot/v1/robots/hsmibot/command-acks` | COMMAND_ACK |
| Robot -> Backend | `hsmibot/v1/robots/hsmibot/step-results` | STEP_RESULT |
| Backend -> robot | `hsmibot/v1/robots/hsmibot/result-acks` | RESULT_ACK |

Examples use fictitious IDs:

```json
{"schemaVersion":1,"type":"COMMAND","robotId":"hsmibot","commandId":101,"workflowRunId":201,"stepRunId":301,"stepType":"CONDITION","action":"WAIT","input":{"duration_seconds":1},"expiresAt":"2026-11-01T00:05:00Z"}
```

```json
{"schemaVersion":1,"type":"COMMAND_ACK","robotId":"hsmibot","commandId":101,"workflowRunId":201,"stepRunId":301,"status":"RECEIVED"}
```

```json
{"schemaVersion":1,"type":"STEP_RESULT","robotId":"hsmibot","commandId":101,"workflowRunId":201,"stepRunId":301,"status":"SUCCEEDED","output":{"duration_seconds":1},"error":null}
```

```json
{"schemaVersion":1,"type":"RESULT_ACK","robotId":"hsmibot","commandId":101,"workflowRunId":201,"stepRunId":301,"status":"ACCEPTED"}
```

FAILED results instead require `status="FAILED"`, `output=null` and a nonblank error string <=256 characters.
RECEIVED is a delivery receipt; it does not complete a step. A result may arrive before its receipt.
A late receipt cannot regress completed state. No RUNNING/progress, cancel command, navigation, sensors,
fleet registration, WebSocket/G4 or ROS functionality is introduced.

TLS server certificate and hostname verification stay enabled. JSSE trust/key stores support private CAs
and optional mutual TLS. Broker credentials are distinct from HTTP gateway shared secrets and Account JWTs.
MQTT does not disclose publisher identity to subscribers: **the broker must enforce per-principal ACLs**.
Give Backend write access only to commands/result-acks and read access only to command-acks/step-results;
give the hsmibot principal the inverse. Deny anonymous clients, other robot topics, wildcard grants,
unauthorized publication and retained command/result publication. Validate these ACLs before enabling MQTT.
Payload robot/command/run/step checks supplement the broker's authentication; they cannot replace its ACLs.

## Delivery, transactions and recovery

1. Run creation commits a QUEUED StepRun and a QUEUED MQTT command together; no network call occurs there.
   Explicit HTTP start transitions the run RUNNING. The scheduler does not dispatch an unstarted run.
2. Dispatcher locks run then command, validates ownership/state/expiry, records DISPATCHED/DELIVERED and
   an attempt, then commits. Only after the transactional proxy returns does it publish the command.
3. The command ID, payload and absolute expiry remain stable across retries. An accepted publish or
   broker PUBACK is not evidence of robot execution. Committed DELIVERED rows retry every configured interval
   until result or expiry; command receipt alone does not stop retries. The robot MUST durably deduplicate
   by commandId (also compare run/step/input), ACK repeated commands, execute WAIT once, and replay its cached result.
   MQTT QoS 1 alone does not provide exactly-once physical execution.
4. Inbound validates strict JSON, exact topic, QoS, nonretained flag, configured robot DB mapping,
   run/step relationships, command ownership, deadline and legal states. The run lock serializes duplicates,
   cancellation and result handling. Terminal output is immutable; identical redelivery returns the same
   result ACK, including after expiry. A conflicting terminal result is rejected, never overwritten.
5. Result processing updates StepRun, TaskRun, WorkflowRun, context/history and gateway_message in one
   transaction. Only after commit is RESULT_ACK published. MQTT's inbound PUBACK also follows commit.
   Unexpected DB failures escape the callback without PUBACK; poison/invalid messages are discarded
   without an application ACK. The robot retries its result until RESULT_ACK, across reconnect/restarts.
6. Client reconnect creates a fresh MQTT client with the same client ID and cleanStart=false,
   session expiry 86400 seconds, reestablishes subscriptions, and scans the DB queue again. No RAM-only
   outbound queue is used for recovery. Lost result ACKs are recovered by result redelivery.
7. Expired unsent commands cancel the waiting step/task/run; expired dispatched commands become EXPIRED
   and place step/run in RECONCILING, preserving ambiguity. They are never reexecuted under a new ID.
   No application result ACK is sent for a newly arriving expired result. Disabling MQTT freezes its
   commands; it does not transfer them to HTTP or backend WAIT execution. Cancel changes DB state;
   it does not prove the robot stopped (this slice only waits one second).

Run one backend instance for this first slice. Row locks protect result processing, but no distributed
publisher lease/fleet scheduler is claimed. Application time is stored in existing local timestamp columns;
use `-Duser.timezone=UTC` consistently on staging so wire expiry and existing runtime checks share a clock.

## Exact staging sequence (not executed by this task)

1. Keep `MQTT_ENABLED=false`. Use the separately prepared MQTT database, never WSS/G4.
   Follow [C4.1 migration preparation and compatibility gates](flyway-v34-c41.md); the public schema
   must validate through V39, including V38 transport, before startup. Raw empty-DB Flyway still needs
   the documented existing V18 preparation. Never repair/baseline an existing database or use ddl-auto=update.
2. Select the existing robot row that represents `hsmibot` and its House. Confirm the authenticated USER
   is an ACTIVE OWNER/MEMBER of that House; ADMIN cannot run it. No new robot/House is seeded by this slice.
3. Configure broker MQTT 5 TLS, distinct Backend/robot credentials, persistent sessions and the exact ACLs above.
   Install its CA into a JSSE truststore if not publicly trusted. For mTLS also configure a key store.
   Keep secrets in the deployment secret store; never commit them or place them in MQTT JSON.
4. Set the following environment values (substitute deployment values; examples are placeholders):

   ```sh
   MQTT_ENABLED=true
   MQTT_ROBOT_DATABASE_ID=<existing-numeric-robot-id>
   MQTT_URI=ssl://<broker-hostname>:8883
   MQTT_USERNAME=<backend-principal>
   MQTT_PASSWORD=<from-secret-store>
   MQTT_CLIENT_ID=hsmibot-backend-staging
   MQTT_TOPIC_PREFIX=hsmibot/v1/robots/hsmibot
   MQTT_RETRY_SECONDS=5
   ```

   JVM options: `-Duser.timezone=UTC`; optionally `-Djavax.net.ssl.trustStore=/absolute/path/ca.p12`
   and a protected truststore password setting. Never disable hostname/certificate checks.
   DB_* and existing auth secrets must point to the reviewed isolated staging environment. Flyway stays
   opt-in; do not turn it on as a side effect of enabling MQTT. Build with `mvn clean verify`.
5. With MQTT disabled or before creating runtime rows, provision a fresh definition in the isolated DB:

   ```sh
   psql "$STAGING_DATABASE_URL" -v ON_ERROR_STOP=1 \
     -v account_id=<owner-account-id> -v robot_id=<existing-robot-id> \
     -f scripts/mqtt-wait-definition.sql
   ```

   The script validates the relationship, creates only Workflow/Task/Step definition rows transactionally,
   and prints workflow_id. It never creates or updates WorkflowRun/StepRun/result rows. Record this ID.
   The fixture is intentionally outside Flyway and does not change the editor's activation rules.
6. Start Backend with the reviewed staging config. Start a robot-side v1 WAIT consumer that persists
   command dedupe/result cache before side effects, rejects expired commands, waits one second and publishes
   the exact receipt/result above. This task supplies the Backend and shared contract, not a production robot agent.
7. Use an eligible Account access JWT (normal login) to create a **new** run, then start it:

   ```sh
   curl --fail-with-body -H "Authorization: Bearer $ACCESS_TOKEN" \
     -H 'Content-Type: application/json' -d '{"robotId":<numeric-robot-id>}' \
     "$BACKEND_URL/api/workflows/<workflow-id>/runs"
   curl --fail-with-body -X POST -H "Authorization: Bearer $ACCESS_TOKEN" \
     "$BACKEND_URL/api/workflow-runs/<new-run-id>/start"
   curl --fail-with-body -H "Authorization: Bearer $ACCESS_TOKEN" \
     "$BACKEND_URL/api/workflow-runs/<new-run-id>"
   ```

   Create returns HTTP **200** with the existing data envelope; record new run and step IDs from it.
   Confirm the command topic carries those IDs, receipt does not complete the step, and RESULT_ACK arrives
   only after DB completion. GET must show the new StepRun, TaskRun and WorkflowRun all SUCCEEDED.
8. On the isolated environment, redeliver the same result; expect another identical ACK with one persisted
   terminal result. Restart Backend between command commit/publication, reconnect the robot, and drop one
   result ACK; confirm stable command ID, one robot execution and replayed ACK. Verify HTTP polling never
   returns that command and HTTP ACK returns 409. Test invalid credentials/ACL publication, wrong robot/IDs,
   malformed/expired results and broker reconnect. Capture IDs/statuses/counts, never secrets or real PII.
   A real-broker/robot restart acceptance remains required before claiming staging or hardware integration.

## Verification scope

Automated tests create fresh definitions, then create new runtime rows through JWT HTTP, use an isolated
loopback TLS MQTT 5 protocol fixture with the real Paho client, simulate disconnect/delayed delivery and
assert SUCCEEDED. The fixture is deliberately not a production broker or robot. Additional tests cover
persistent outbox worker reconstruction, failed publish retry, concurrent duplicate result delivery,
commit failure rollback/no ACK, expiry, cancellation, strict JSON, House/JWT checks and transport exclusion.
C4.1 actually ran dedicated PostgreSQL migration regressions; see [its migration audit](flyway-v34-c41.md).

C4 historical regression: `mvn -q clean verify` passed with **205 executed tests, 0 failures/errors**;
150 PostgreSQL opt-in tests were skipped because no `PG_AUTH_TEST_URL` was supplied. The 22 MQTT tests
passed, including the TLS wire, full context restart and additive V38 SQL tests (H2 PostgreSQL mode).
OpenAPI JSON/YAML and Swagger UI checks are included. Existing House/Mapping test temporary directories
are canonicalized with `toRealPath()` so macOS `/var` aliases satisfy the unchanged private-storage policy.
