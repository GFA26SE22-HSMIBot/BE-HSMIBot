# C7: one real MQTT WAIT on Mac

Status (2026-10-24): **NO-GO for live execution**. The operator confirmed exclusive use of
`hsmibot-backend-active`. Its raw client password, the verified Mac CA/truststore, and the
standalone Mock Robot launcher/readiness/evidence are still unavailable. No live Backend,
workflow, broker/container, ROS Agent, MQTT Gateway or hardware was started for this preparation.

The harness runs the real Spring Boot application, production HTTP controllers, JWT/House
authorization, PostgreSQL repositories/state machine, C4 outbox/inbox and the existing Paho
MQTT 5 client. It adds no transport, endpoint or wire-contract change. It lives on the test
classpath and is absent from the production JAR. Java 21, Maven and Python 3.9+ are required.

## Database and offline prerequisites

Use only the existing PostgreSQL server at `127.0.0.1:55432`, database
`hsmibot_mqtt_integration_c41`, non-superuser owner `hsmibot_mqtt_c41`, schema `public`.
The harness rejects every other JDBC URL, including URL query overrides, before connecting;
it then checks the server's database/schema identity and role privileges. It does not access
the WSS/G4 or production database. Do not start Docker to run these instructions.

The existing private `/private/tmp/hsmibot-mqtt-c41/db.env` uses Java properties syntax:

```properties
DB_URL=jdbc:postgresql://127.0.0.1:55432/hsmibot_mqtt_integration_c41
DB_USERNAME=hsmibot_mqtt_c41
DB_PASSWORD=<existing isolated-database password>
```

Never replace that file with a legacy `.env`. The selected database has the reviewed C4.1
V1–V39 history, including the explicit historical V18 preparation described in
[the C4.1 migration audit](flyway-v34-c41.md). The harness compares all 39 checksums and
validates production entity mappings; runtime Flyway is **disabled**, Hibernate is **validate**.
It never bootstraps public again, repairs history, resets a database or drops tables.

From the repository root on Mac:

```sh
# First-time setup only; already completed on this Mac. Refuses to overwrite private files.
python3 scripts/c7.py init /private/tmp/hsmibot-c7 --db /private/tmp/hsmibot-mqtt-c41/db.env

# Run/re-run these after a source change, or after 24 hours.
python3 scripts/c7.py offline /private/tmp/hsmibot-c7/c7.json
python3 scripts/c7.py inspect /private/tmp/hsmibot-c7/c7.json
```

`offline` executes the affected MQTT/contract/discovery/guard tests, then real PostgreSQL
readiness and migration regressions. PostgreSQL tests create unique compatibility schemas
and retain them. The fixture compatibility test inserts definition rows in a transaction
and rolls them back; PostgreSQL sequence values may advance. It creates no WorkflowRun.
It never invokes Spring Boot's application runtime or opens MQTT connections. Successful
completion writes a private, source-fingerprinted `offline-passed.json` marker. Failures
leave private `offline.log`, `database-inspect.log` or `postgres.log` for local diagnosis.

## Private artifacts required before live C7

`init` creates `/private/tmp/hsmibot-c7` mode 0700, a mode 0600 `c7.json`, random
`bootstrap.properties` and `truststore.password`. Keep all private files outside Git, mode
0600, owned by the local operator. `/private/tmp` is temporary; preserve approved evidence
privately before OS cleanup. The generated bootstrap secrets are only for this isolated test.

1. Provision the **raw client password** for `hsmibot-backend-active` through the agreed
   private channel. The broker password hash file is not a usable client credential.
   Create the exact JSON format without placing the password in shell history/arguments:

   ```sh
   python3 - <<'PY'
   import getpass, json, os
   p = '/private/tmp/hsmibot-c7/mqtt-credentials.json'
   password = getpass.getpass('Backend MQTT client password: ')
   if not password or password.startswith(('$7$', '$6$')):
       raise SystemExit('Raw client password required')
   with os.fdopen(os.open(p, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), 'w') as f:
       json.dump({'username': 'hsmibot-backend-active', 'password': password}, f)
   PY
   ```

2. Obtain only the public CA from the verified Pi file
   `/srv/hsmibot/c6-broker/tls/ca.pem`, using an authenticated channel and the actual approved
   Pi SSH login. Place it at `/private/tmp/hsmibot-c7/ca.pem`, mode 0600. No Pi SSH login
   or transfer command is assumed here. Do not copy server private keys or password hashes.
   Compare the following fingerprint with the same command run on the Pi's verified file:

   ```sh
   openssl x509 -in /private/tmp/hsmibot-c7/ca.pem -noout -fingerprint -sha256
   keytool -importcert -noprompt -alias hsmibot-c7-ca \
     -file /private/tmp/hsmibot-c7/ca.pem \
     -keystore /private/tmp/hsmibot-c7/truststore.p12 -storetype PKCS12 \
     -storepass:file /private/tmp/hsmibot-c7/truststore.password
   chmod 600 /private/tmp/hsmibot-c7/truststore.p12
   ```

   Import only after fingerprint verification. In private `c7.json`, set `caSha256` to the
   verified SHA-256 DER certificate fingerprint (64 hex digits, colons optional).
   The harness checks this fingerprint and the truststore contents. Java subsequently
   validates the actual broker chain and DNS hostname; it never disables TLS verification.

3. Set `exclusiveBackendConfirmed` to `true` in private `c7.json`, recording the operator's
   existing confirmation. Only this laptop may hold/use the Backend publisher credential
   during C7. The database advisory lock prevents concurrent copies of this harness against
   this DB; it cannot fence another laptop/database. Broker principal ACLs and exclusive
   credential custody establish command ownership. MQTT client IDs do not establish it.

4. Robot Codex must supply a standalone **Mock only**, using principal `hsmibot-robot`,
   the canonical contract below and durable deduplication. Its actual launcher/config paths
   remain a blocker. It must be subscribed and ready for exactly one CONDITION/WAIT with
   integer duration 1 before it supplies this fresh local readiness artifact:

   ```json
   {"ready":true,"at":"<current RFC3339 UTC timestamp>",
    "brokerUri":"ssl://hsmibot.tailefcec3.ts.net:8883",
    "robotId":"hsmibot","capability":"CONDITION/WAIT:1"}
   ```

   Place the Robot-confirmed artifact at `/private/tmp/hsmibot-c7/mock-ready.json`, mode
   0600, within ten minutes of launch. Do not manufacture readiness before its offline
   regression/subscription checks pass. `mock-evidence.json` must not exist before the attempt.

5. Arrange a wrapper/transfer from the Mock's actual evidence path to
   `/private/tmp/hsmibot-c7/mock-evidence.json`. The Mock must produce the complete JSON
   within the harness's 45-second result window. Write to a mode 0600 temporary file then
   atomically rename on Mac, so readers never see partial JSON. This is an **operator evidence
   format**, not a new MQTT payload or a change to the v1 contract:

   ```json
   {"schemaVersion":1,"robotId":"hsmibot","commandId":101,
    "workflowRunId":102,"stepRunId":103,
    "brokerUri":"ssl://hsmibot.tailefcec3.ts.net:8883",
    "executionCount":1,"waitElapsedMillis":1000,
    "messages":[
      {"topic":"hsmibot/v1/robots/hsmibot/commands","qos":1,"retain":false,"payload":{}},
      {"topic":"hsmibot/v1/robots/hsmibot/command-acks","qos":1,"retain":false,"payload":{}},
      {"topic":"hsmibot/v1/robots/hsmibot/step-results","qos":1,"retain":false,"payload":{}},
      {"topic":"hsmibot/v1/robots/hsmibot/result-acks","qos":1,"retain":false,"payload":{}}
    ]}
   ```

   Replace the example IDs with the actual command IDs and every `{}` with the exact observed
   canonical JSON payload. Report actual elapsed wait time, at least 1000 ms; do not replace
   it with the requested duration. For this first happy-path acceptance, require exactly
   these four messages in order and one execution. Any retransmission makes this attempt
   NO-GO for review even though the production transport supports idempotent redelivery.

Artifact-only preflight (no TLS/MQTT socket, no Backend, no fixture writes):

```sh
python3 scripts/c7.py check /private/tmp/hsmibot-c7/c7.json
```

Passing `check` means only `ARTIFACTS_READY_ONLY_TLS_AND_MQTT_NOT_CONNECTED`. It is not an
E2E GO. Credential authentication and real TLS are verified only by the later live attempt.

## Supported production configuration

| Production setting | C7 value/source |
| --- | --- |
| `MQTT_ENABLED` → `app.robot.mqtt.enabled` | `true` only in this guarded harness; default remains `false` |
| `MQTT_URI` | `ssl://hsmibot.tailefcec3.ts.net:8883` |
| `MQTT_USERNAME`, `MQTT_PASSWORD` | private credential JSON; username `hsmibot-backend-active` |
| `MQTT_ROBOT_DATABASE_ID` | generated isolated fixture robot ID, mapped to wire `hsmibot` |
| `MQTT_CLIENT_ID` | `hsmibot-backend-c7`; session identity, never authorization |
| `MQTT_TOPIC_PREFIX` | `hsmibot/v1/robots/hsmibot` |
| `MQTT_RETRY_SECONDS` | `5` |
| JVM `javax.net.ssl.trustStore`, `trustStoreType`, `trustStorePassword` | private PKCS12 file/type/password, set inside JVM; password never placed on CLI |
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | private properties above |
| `FLYWAY_ENABLED`, `spring.jpa.hibernate.ddl-auto` | `false`, `validate` |
| `JWT_SECRET`, `EMAIL_OTP_SECRET`, `HSMIBOT_ADMIN_EMAIL`, `HSMIBOT_ADMIN_PASSWORD` | generated private bootstrap properties |

Normal production URL precedence is `DB_RUNTIME_URL`, `SUPABASE_RUNTIME_DB_URL`, `DB_URL`,
`SUPABASE_DB_URL`. Username/password precedence is runtime DB, runtime Supabase, ordinary
Supabase, ordinary DB. C7 avoids this ambiguity: a highest-priority Spring property source
pins the exact datasource and MQTT settings above, bypasses `.env` import and binds HTTP
only to `127.0.0.1:18087` (configurable `serverPort`). It disables schedule/mission recovery
and face/map cleanup workers. Existing HTTP polling cannot claim MQTT commands because
the C4 `transport=MQTT` ownership filter remains in use. No legacy gateway secret is needed.

Canonical paths: [JSON schema](mqtt-v1.schema.json), [Robot integration contract](robot-gateway-mqtt-v1.md),
[transport behavior](mqtt-transport.md). There are no C7 wire additions.

| Exact topic | Backend principal | Robot principal | QoS / retain |
| --- | --- | --- | --- |
| `hsmibot/v1/robots/hsmibot/commands` | publish | subscribe | 1 / false |
| `hsmibot/v1/robots/hsmibot/command-acks` | subscribe | publish | 1 / false |
| `hsmibot/v1/robots/hsmibot/step-results` | subscribe | publish | 1 / false |
| `hsmibot/v1/robots/hsmibot/result-acks` | publish | subscribe | 1 / false |

Broker ACLs must deny every other action for these principals. All four payloads carry
`schemaVersion`, `type`, `robotId`, `commandId`, `workflowRunId`, `stepRunId` unchanged.
COMMAND carries `stepType=CONDITION`, `action=WAIT`, `input={"duration_seconds":1}` and
`expiresAt`. The reply chain is COMMAND_ACK/RECEIVED, STEP_RESULT/SUCCEEDED with
`output={"duration_seconds":1}`, `error=null`, then RESULT_ACK/ACCEPTED.
Use integer JSON 1, not 1.0 or a string. Refer to the canonical schema for the complete
required/rejected field rules and expiry/reconnect behavior.

## One future live attempt, only after all prerequisites pass

Do not run this while Mock readiness or private artifacts remain unverified:

```sh
python3 scripts/c7.py run /private/tmp/hsmibot-c7/c7.json
```

The runner reserves an exclusive `attempt.json`, holds a C7 PostgreSQL advisory lock,
validates TLS, provisions one isolated definition/owner/robot, and starts real Spring Boot
with production admin bootstrap enabled. It waits for successful Paho authentication and
QoS 1 subscription before creating a run. Invalid credentials cannot launch a workflow.

The fixture is one ACTIVE definition with one CONDITION/WAIT step, duration integer 1,
timeout 120 seconds and no retries. A fictitious, verified USER and OWNER membership are
created directly in the integration fixture. The runner issues its access JWT through the
production `JwtService` in memory; this tests runtime Bearer/House authorization, not live
registration, OTP or login. The separate production bootstrap ADMIN cannot run this workflow.

The exact existing HTTP trigger sequence is:

```text
POST http://127.0.0.1:18087/api/workflows/{workflowId}/runs
Authorization: Bearer <eligible OWNER access JWT>
Content-Type: application/json
{"robotId":<fixture robot database ID>}

POST http://127.0.0.1:18087/api/workflow-runs/{runId}/start
Authorization: Bearer <same access JWT>
(no body)

GET http://127.0.0.1:18087/api/workflow-runs/{runId}
Authorization: Bearer <same access JWT>
```

Each returns HTTP 200 with the existing `data` envelope. Creation commits a newly created
WorkflowRun/TaskRun/StepRun and command; dispatch waits for `/start` to commit RUNNING.
The harness makes each POST once. Do not manually duplicate them or retry after an ambiguous
HTTP response. A previous attempt marker blocks another launch until explicit review.

GO requires all four real wire payloads, exact common IDs and one Mock execution, matching
the command reconstructed from the committed command row and Backend-observed replies.
Immediately before the existing inbox publishes RESULT_ACK, an observer opens an independent
PostgreSQL connection and proves the committed result, SUCCEEDED run/task/step, receipt/result
rows and ACKED outbox. No active transaction may remain. It then delegates publication to
the same production Paho client. The Mock's observed ACCEPTED ACK proves delivery; no second
Backend MQTT client or broad observer ACL is used. After another retry interval, the runner
rechecks exactly one run/step/command and one dispatch attempt. Unexpected messages, wrong IDs,
duplicates, missing committed result, missing Mock ACK evidence or timeout cause NO-GO and shutdown.

Private evidence: `attempt.json`, `db-before-result-ack.json`, `mock-evidence.json`,
`go-evidence.json`, `backend.log`. Console success contains only IDs and settled outbox state.
The application closes automatically after GO or failure. Do not share raw private logs
without local review/redaction.

## Stop / rollback

From another Mac terminal, while the runner is active:

```sh
python3 scripts/c7.py stop /private/tmp/hsmibot-c7/c7.json
```

This verifies that the recorded PID belongs to this C7 main/config before SIGTERM. If no
PID file exists, the runner has not started or has already closed. Do not use broad `pkill`.
Stop the standalone Mock using its owner-provided launcher command; that command is still
pending. No broker/container/hardware shutdown is part of this Backend task.

Rollback is to stop this isolated Backend and preserve its database/evidence. Normal application
MQTT stays disabled by default. Never reset, truncate, drop, edit migration history, repair,
delete the attempt marker to force a retry, or point a regular MQTT-enabled Backend at this
database after a partial attempt. A pending command remains durable; review its IDs/status
and expiry before authorizing recovery or another isolated test. No source rollback is needed
for production: all C7 executable Java is test-only.

## Verification recorded for this preparation

- Affected offline tests: **36 passed, 0 failed/errors/skipped** (MQTT contract, transaction,
  authorization, invalid payload, deduplication, expiry, reconnect/restart, legacy transport
  exclusion, migration discovery and C7 guards).
- Real PostgreSQL tests against the isolated C4.1 DB: **6 passed, 0 failed/errors/skipped**:
  database/history identity, production Hibernate schema validation, fixture rollback, and
  three C4.1 compatibility regressions. No PostgreSQL skip is counted as a pass.
- The already-prepared-public bootstrap test and the broader historical PostgreSQL suite
  were not selected or rerun. The original V18 raw-chain failure remains an expected regression
  assertion, not a successful unsupported empty-DB bootstrap.
- Artifact-only `check`: **NO_GO MISSING_PRIVATE_FILE** at missing Mock readiness, with
  operator exclusivity recorded. No attempt marker, Backend runtime or live workflow was created.
- Real broker authentication, TLS from this Mac and the live four-message E2E remain
  **not run** pending the private artifacts and Robot Codex readiness.
