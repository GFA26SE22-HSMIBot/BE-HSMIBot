# C7: one real MQTT WAIT on Mac

Status (2026-10-25): attempt-01 is consumed and durably canceled with zero dispatches.
**Use the attempt-02 commands below; do not rerun setup/offline/run in the attempt-01 directory.**
The new coordinator is offline preparation only. Live execution still requires separate approval,
exclusive use of `hsmibot-backend-active`, and staging all three public coordinator scripts on Pi.
Robot baseline remains 4caef9c. No live attempt-02 has been started.

The harness runs the real Spring Boot application, production HTTP controllers, JWT/House
authorization, PostgreSQL repositories/state machine, C4 outbox/inbox and the existing Paho
MQTT 5 client. It adds no transport, endpoint or wire-contract change. It lives on the test
classpath and is absent from the production JAR. Java 21, Maven and Python 3.9+ are required.

## Attempt-02: retained history and automatic coordination

The only accepted historical runtime is an explicit list of hash-pinned C7 attempts whose run,
task, step and MQTT WAIT command are all CANCELED, never started/dispatched (attempts=0,
no delivery/ACK timestamps or inbox receipts). Unknown rows, additional tasks/steps/commands,
nonterminal records, changed evidence, missing cleanup proof and leftover PID markers fail closed.
This deliberately does not authorize reuse of successfully executed or previously dispatched runs.
The same checks run under the C41 advisory lock before provisioning and before dispatch.
Current IDs must exceed every approved historical command/run/step ID. Mock tombstone existence
is checked independently on Pi before launching its one-shot. Only in these C7 contexts, the SSE notification publisher is suppressed so even historical
pending notification rows remain untouched; event persistence and MQTT workers are unchanged.
No migration, sequence reset,
history deletion, general activation change or MQTT protocol change is involved.

Prepare once on Mac (already prepared during this task):

```sh
python3 scripts/c7_coordinate.py prepare \
  --previous /private/tmp/hsmibot-c7/c7.json \
  --state /private/tmp/hsmibot-c7-attempt-02
python3 scripts/c7.py offline /private/tmp/hsmibot-c7-attempt-02/c7.json
python3 scripts/c7_coordinate.py check /private/tmp/hsmibot-c7-attempt-02/c7.json
```

Expected final preflight lines:

```text
ARTIFACTS_READY_ONLY_TLS_AND_MQTT_NOT_CONNECTED
C7_ATTEMPT_02_ARTIFACTS_PASS (no SSH/MQTT/runtime started)
```

`prepare` never reads MQTT passwords: it references existing private credential/truststore/bootstrap
paths, creates only the new 0700 directory and 0600 config, and hashes nonsecret prior evidence.
The existing Backend artifact check validates credentials privately. `previousAttempts` contains
`stateDirectory` and a `files` map of SHA-256 digests; never edit it to conceal a history mismatch.
`coordinator` pins the existing SSH known-hosts file and the already verified Pi paths. State,
markers, dispatch, readiness, raw/adapted evidence and logs are separate on each host. Preparation
allocates no public runtime IDs; only the future production create-run API allocates committed IDs.
Offline tests create runtime rows only in fresh retained PostgreSQL test schemas.

Stage the public scripts before live authorization, using the already verified ED25519 key:

```sh
C7_SSH=(-o BatchMode=yes -o StrictHostKeyChecking=yes -o HostKeyAlgorithms=ssh-ed25519
        -o UserKnownHostsFile=/private/tmp/hsmibot-c7/pi-known-hosts
        -o GlobalKnownHostsFile=/dev/null)
ssh-keygen -lf /private/tmp/hsmibot-c7/pi-known-hosts -E sha256
# Must be SHA256:2lkrWt+kUrsahKl8umSyxPP1jIWCBvn37v/y9zSbyuQ (ED25519).
scp "${C7_SSH[@]}" scripts/c7_coordinate.py scripts/c7_mock_observer.py scripts/c7_evidence.py \
  hsmibot@hsmibot.tailefcec3.ts.net:/home/hsmibot/.local/share/hsmibot-c7-observer/
ssh "${C7_SSH[@]}" hsmibot@hsmibot.tailefcec3.ts.net \
  'chmod 600 /home/hsmibot/.local/share/hsmibot-c7-observer/c7_coordinate.py /home/hsmibot/.local/share/hsmibot-c7-observer/c7_mock_observer.py /home/hsmibot/.local/share/hsmibot-c7-observer/c7_evidence.py && sha256sum /home/hsmibot/.local/share/hsmibot-c7-observer/c7_coordinate.py /home/hsmibot/.local/share/hsmibot-c7-observer/c7_mock_observer.py /home/hsmibot/.local/share/hsmibot-c7-observer/c7_evidence.py'
shasum -a 256 scripts/c7_coordinate.py scripts/c7_mock_observer.py scripts/c7_evidence.py
```

Compare all three hashes. These files stay outside the Robot repository. No Robot credential
is copied, retrieved or displayed. Do not create the Pi attempt-02 directory manually: the
coordinator creates it exclusively at `/home/hsmibot/.local/state/hsmibot-c7-observer/attempt-02`.
The original Mock state directory and `command-1.jsonl` tombstone are never removed or replaced.
The coordinator rechecks script hashes and Robot HEAD/script baseline 4caef9c before launch.

After **separate live approval**, the complete coordinated execution is one Mac command:

```sh
python3 scripts/c7_coordinate.py run /private/tmp/hsmibot-c7-attempt-02/c7.json
```

It owns the Backend launcher, observes committed dispatch.json, and opens one pinned SSH
connection. The Pi session persists the new handoff, arms/polls its readiness watcher, reports
WATCHING, and waits for a session-bound START control reply before launching the existing Mock
observer. This control reply only starts the Mock; it never calls the Backend `/start` API.
The persistent Pi process polls readiness every 100 ms. Native SUBSCRIPTIONS_READY and actual
QoS 1 grants are validated with `c7_evidence.ready(...)` on both hosts, including IDs, session,
connection epoch and remaining Mock lifetime. The Mac also requires transfer age <2 seconds
and command lifetime >10 seconds before atomic, no-clobber readiness publication. A bounded
one-second wait accommodates the previously measured sub-second Pi clock lead; greater skew
or stale readiness fails closed. The Backend retains its authoritative 10-second freshness,
75-second handoff wait, >10-second remaining lifetime and publication deadline checks.

The Pi streams the completed, original Mock JSONL after its owned process exits. Mac retains
it verbatim and calls the existing adapter; missing/mismatched ACKs or nonzero Mock exit never
produce success evidence. This removes both time-sensitive manual SCP steps. Backend alone
calls the production create/start APIs and uses the existing MQTT outbox/inbox/result-ACK path.
GO still requires Backend go-evidence.json and its independent committed-before-ACK proof.

The coordinator and Mock are single-use and bounded. On timeout, SSH failure, interruption or
invalid evidence, the coordinator stops only its verified Java child, closes the SSH control
pipe (the Pi terminates only its owned Mock), and checks the database fence. If necessary and
only after its Backend exits, it invokes the existing scoped MQTT-disabled `cancel`. Cleanup
has bounded waits, preserves all files and records `coordinator-cleanup.json`; any ownership,
process or database uncertainty returns NO_GO/CLEANUP_REQUIRED, never successful cleanup.
Do not relaunch the same command after failure. `backend.log` and `cancel.log` refuse overwrite.

Stop with Ctrl-C in the owning Mac terminal. For independent recovery after coordinator loss:

```sh
python3 scripts/c7.py stop /private/tmp/hsmibot-c7-attempt-02/c7.json
python3 scripts/c7.py fenced /private/tmp/hsmibot-c7-attempt-02/c7.json
# Only if the Backend is stopped and the read-only fence fails; starts MQTT-disabled Spring:
python3 scripts/c7.py cancel /private/tmp/hsmibot-c7-attempt-02/c7.json
python3 scripts/c7.py fenced /private/tmp/hsmibot-c7-attempt-02/c7.json
```

A missing PID after normal exit makes `stop` return NO_GO; it is never proof of cleanup.
`fenced` is read-only and must report C7_ATTEMPT_FENCED. No attempt-01 cancel is required.
Keep its artifacts and database records intact. Reconfirm Backend principal exclusivity and
clock synchronization before authorizing live execution; preflight PASS is artifact readiness,
not proof of a broker connection, remote staging, fresh clocks or live E2E success.

## First-attempt reference only: database and offline prerequisites

The remaining first-attempt commands describe the original harness. Do not execute them in
`/private/tmp/hsmibot-c7`; that directory now holds consumed evidence. Use the attempt-02
commands above for all new preparation and execution.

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
and retain them. New PostgreSQL orchestration tests run production services and MockMvc against
a fresh `mqtt_c7_*` schema, retaining synthetic fixtures and runtime rows there for review.
They do not create fixture/runtime rows in public. Spring test contexts and local TLS fixtures
exercise offline behavior; no C7 Backend runtime or real broker connection is started. Successful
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
   Pi SSH login. Place it at `/private/tmp/hsmibot-c7/broker-ca.pem`, mode 0600. No Pi SSH login
   or transfer command is assumed here. Do not copy server private keys or password hashes.
   Compare the following fingerprint with the same command run on the Pi's verified file:

   ```sh
   openssl x509 -in /private/tmp/hsmibot-c7/broker-ca.pem -noout -fingerprint -sha256
   keytool -importcert -noprompt -alias hsmibot-c7-ca \
     -file /private/tmp/hsmibot-c7/broker-ca.pem \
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

4. No running Mock is required by artifact-only `check`. Readiness must **not exist** before
   the attempt: a new `sessionId` and committed IDs are generated later. Existing
   `dispatch.json`, `attempt.json`, `mock-ready.json` or `mock-evidence.json` block a new run.
   Preserve prior attempts; never remove these files to force a retry.

```sh
python3 scripts/c7.py check /private/tmp/hsmibot-c7/c7.json
```

Passing prints `ARTIFACTS_READY_ONLY_TLS_AND_MQTT_NOT_CONNECTED`. Authentication and the
actual server chain/hostname are verified only during a separately authorized live attempt.
The `c7.json` schema and its existing keys are unchanged. Its two handoff paths remain:
`mockReadyFile=/private/tmp/hsmibot-c7/mock-ready.json` and
`mockEvidenceFile=/private/tmp/hsmibot-c7/mock-evidence.json`.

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

## Phased orchestration and fixture boundaries

The future runner opens a short MQTT-disabled Spring context to provision only the fixture,
closes it, then opens the real MQTT-enabled context. Both use production admin bootstrap,
the pinned C41 public database, Flyway disabled and Hibernate validate. No fixture is
provisioned by `check`, `inspect` or the commands run during this implementation task.

Audit of supported paths found:

- Runtime create requires an eligible USER, ACTIVE House membership, a Robot in that House,
  and one Task/Step carrying execution input. ADMIN cannot be the owner.
- `HouseService.create` creates the House, OWNER and default AwayMode correctly.
  `WorkflowService.create/addTask/addStep` creates the WAIT definition as DRAFT.
- No robot provisioning API exists. Account verification would require a separate Auth/OTP
  integration. The test-only fixture uses existing Account/Robot repositories to bootstrap
  a fictitious verified USER and OFFLINE Robot. No credentials are assigned to that USER.
- The definition API has no `paramIn` setter and activation only supports NAVIGATE + a READY
  Map. The fixture sets the legacy WAIT execution input through `TaskStepRepository` and
  deliberately retains DRAFT; the existing runtime create API accepts it. It never fabricates
  an ACTIVE definition, creates a fake Map or changes production validation.

These limited repository fixture exceptions are tested on PostgreSQL and H2. This is a
transport acceptance, not registration/OTP, robot pairing or WAIT definition activation
acceptance. Production code, migration SQL and the canonical MQTT v1 contract are unchanged.

The NAVIGATE-only activation restriction is real, but **DRAFT is not a C4 MQTT dispatch
blocker**: the existing runtime create/start and mqttPending/prepare paths do not require
an ACTIVE definition. `draftWaitCompletesThroughProductionOutboxAndInboxWithoutActivation`
now proves the whole path on H2 and real isolated PostgreSQL: production outbox sends exactly
one integer WAIT 1 command after readiness/start, production inbox commits SUCCEEDED states
before publishing ACCEPTED, and the outbox settles. The definition remains DRAFT throughout.
No `/activate` call, fake ACTIVE update or new production action support is needed by
`python3 scripts/c7.py run ...`. This proof uses an offline wire double, not a live broker.

After TLS/authentication succeeds, the runner calls exactly once:

```text
POST /api/workflows/{fixtureWorkflowId}/runs
Authorization: Bearer <in-memory USER JWT from production JwtService>
Content-Type: application/json
{"robotId":<fixture robot database ID>}
```

It proves the independently committed run, step and MQTT command are QUEUED, attempts=0,
then atomically writes `/private/tmp/hsmibot-c7/dispatch.json`. This nonsecret artifact
contains the actual `commandId`, `workflowRunId`, `stepRunId`, broker URI, exact canonical
command/expiry, fixture scope and a fresh `sessionId`. It contains no JWT or password.
The workflow remains QUEUED while the operator starts the Mock with these IDs.

There is a 75-second readiness window within the step's 120-second expiry. Only fresh,
session/ID-bound evidence of successful CONNACK and QoS 1 SUBACK for **both** `commands`
and `result-acks`, followed by the Robot's exact native `SUBSCRIPTIONS_READY` event, permits
the existing `POST /api/workflow-runs/{runId}/start`. Readiness
must be no more than ten seconds old and expiry must have more than ten seconds remaining.
The actual SESSION_CLAIMED time must also leave more than ten seconds within the Mock's
60-second session; a late connection cannot authorize an already nearly timed-out Mock.
The publication fence rechecks the session/command deadline before network publication,
reserving two seconds for execution/result transit. A publication failure latches NO-GO
and triggers cancellation rather than allowing a later outbox replay.
`SESSION_CLAIMED`, operator-created `ready:true`, and connection without both SUBACKs
are insufficient. A test-only publication observer additionally fences the existing Paho
outbox wire until this gate passes. It creates no MQTT client or transport.

## Observer and evidence adapter

Pi Mock 4caef9c emits `SUBSCRIPTIONS_READY` after successful authentication and both granted
QoS 1 subscriptions; its native JSONL still omits inbound flags. `scripts/c7_mock_observer.py`
imports that Mock and subclasses its existing Evidence and
MqttTransport classes. It observes their actual Paho callbacks, emits connection/SUBACK and
validated wire events into the **same** durable Mock JSONL, and writes a separate atomic
readiness snapshot **only after** the native event is durably written and matches the
observed callbacks, IDs and connection epoch. SUBACK callbacks alone never authorize dispatch.
It reuses the single C5 client, credentials, TLS, subscriptions and
one-shot timer. It imports no ROS, Agent or hardware. Failed/disconnected callbacks write
`ready:false`; the Backend waits boundedly for a successful snapshot.

The wrapper adds operator evidence only, never wire fields. A successful readiness snapshot
carries `sessionId`, actual IDs/robot, `brokerUri`, `capability=CONDITION/WAIT:1`,
`ready=true`, `connected=true`, `connackCode=0`, `connackAt`, SUBACK `at`, and exactly these
subscriptions with actual granted QoS: `hsmibot/v1/robots/hsmibot/commands` (1) and
`hsmibot/v1/robots/hsmibot/result-acks` (1). It additionally preserves `sessionStartedAt`,
`connection_epoch` and the exact native record as `sourceEvent`. The Robot-native shape
(illustrative IDs/timestamp, copied from the 4caef9c runbook) is:

```json
{"event":"SUBSCRIPTIONS_READY","at":"2026-10-24T12:00:00+00:00","broker":"hsmibot.tailefcec3.ts.net","port":8883,"robotId":"hsmibot","commandId":7001,"workflowRunId":7002,"stepRunId":7003,"connection_epoch":1,"qos":1,"subscriptions":["hsmibot/v1/robots/hsmibot/commands","hsmibot/v1/robots/hsmibot/result-acks"]}
```

Both parsers test this same public fixture at
`scripts/tests/fixtures/subscriptions-ready-4caef9c.json`. Wrong/missing IDs, grants,
topics, epoch or a claim-only log cannot authorize dispatch. Raw native evidence stays
unchanged; the extra callback/session fields belong only to the test observer snapshot.

The small `c7_evidence.py` adapter validates actual JSONL: strict JSON/IDs, connection and
both SUBACKs, the correctly ordered native SUBSCRIPTIONS_READY event, exact canonical command,
real four payloads/topics/flags, elapsed time,
matching ACCEPTED ACK, one successful SESSION_END and the actual zero Mock exit code after
transport cleanup (`MOCK_EXIT`). Missing/partial/malformed,
rejected, duplicate or reconnect evidence is NO-GO for this first strict happy-path test.
The summary preserves all original event timestamps/payloads, real elapsed seconds,
integer elapsed milliseconds and the source JSONL SHA-256. It atomically publishes
`mock-evidence.json` without overwriting an existing artifact. It never manufactures
success, ACKs, topics or QoS evidence from a bare unobserved Mock log.

## Exact preparation and future coordination commands

**Do not run the live commands during offline preparation.** First provision the Backend
credential, then run `offline`, `inspect`, and `check` above. Confirm synchronized Mac/Pi UTC
clocks and exclusive use of both Backend and Robot principals before the live session. The following Pi preparation
and SCP commands are for the coordinated session; they were not executed by this task.

On Mac, use the dedicated host-key file already verified against the Pi ED25519 fingerprint
`SHA256:2lkrWt+kUrsahKl8umSyxPP1jIWCBvn37v/y9zSbyuQ`:

```sh
C7_SSH=(-o BatchMode=yes -o StrictHostKeyChecking=yes -o HostKeyAlgorithms=ssh-ed25519
        -o UserKnownHostsFile=/private/tmp/hsmibot-c7/pi-known-hosts
        -o GlobalKnownHostsFile=/dev/null)
```

Before a live attempt, the Pi owner prepares the existing pinned venv using the Robot
runbook and a separate owner-only observer directory (no sudo):

```sh
python3 -m venv "$HOME/.local/share/hsmibot-c7-venv"
"$HOME/.local/share/hsmibot-c7-venv/bin/python" -m pip install \
  -r /home/hsmibot/GFA26SE22-HSMIBot/ros2_ws/src/robot_mqtt_gateway/requirements-mqtt.txt
mkdir -p "$HOME/.local/share/hsmibot-c7-observer" "$HOME/.local/state/hsmibot-c7-observer"
chmod 700 "$HOME/.local/share/hsmibot-c7-observer" "$HOME/.local/state/hsmibot-c7-observer"
```

Stage only these public harness files from Mac, outside the Robot Git tree:

```sh
scp "${C7_SSH[@]}" scripts/c7_mock_observer.py scripts/c7_evidence.py \
  hsmibot@hsmibot.tailefcec3.ts.net:/home/hsmibot/.local/share/hsmibot-c7-observer/
```

After separate authorization, Mac terminal A starts the bounded phased runner:

```sh
python3 scripts/c7.py run /private/tmp/hsmibot-c7/c7.json
```

Terminal B waits for the **new** `dispatch.json`, then copies its nonsecret actual IDs:

```sh
scp "${C7_SSH[@]}" /private/tmp/hsmibot-c7/dispatch.json \
  hsmibot@hsmibot.tailefcec3.ts.net:/home/hsmibot/.local/state/hsmibot-c7-observer/dispatch.json
```

Pi terminal starts exactly one observed Mock. Supply the existing absolute public CA and
Robot password-file paths privately; never pass the password itself. The wrapper reads
all three IDs from the Backend artifact, avoiding manual ID substitution:

```sh
umask 077
PYTHONDONTWRITEBYTECODE=1 "$HOME/.local/share/hsmibot-c7-venv/bin/python" \
  "$HOME/.local/share/hsmibot-c7-observer/c7_mock_observer.py" \
  --mock-script /home/hsmibot/GFA26SE22-HSMIBot/ops/mqtt/mock_robot.py \
  --handoff "$HOME/.local/state/hsmibot-c7-observer/dispatch.json" \
  --readiness-file "$HOME/.local/state/hsmibot-c7-observer/ready.json" \
  --ca-file "${C7_CA_FILE:?set verified absolute public CA path}" \
  --password-file "${C7_PASSWORD_FILE:?set existing absolute Robot password-file path}" \
  --state-dir "$HOME/.local/state/hsmibot-c7-mock" --backend-ready &
C7_MOCK_PID=$!
```

Watch for the Robot's **SUBSCRIPTIONS_READY**, not MQTT_SUBSCRIBED or SESSION_CLAIMED.
On Mac terminal B, promptly copy the
snapshot using a temporary local name and atomic rename. A transient `ready:false` will
not start a workflow; copy again after successful SUBACK, within ten seconds of its `at`:

```sh
scp "${C7_SSH[@]}" \
  hsmibot@hsmibot.tailefcec3.ts.net:/home/hsmibot/.local/state/hsmibot-c7-observer/ready.json \
  /private/tmp/hsmibot-c7/ready-transfer.json
chmod 600 /private/tmp/hsmibot-c7/ready-transfer.json
mv /private/tmp/hsmibot-c7/ready-transfer.json /private/tmp/hsmibot-c7/mock-ready.json
```

The Backend now calls `/start` automatically, once. Do not call it separately. The Mock
must finish with `SESSION_END/GO_RESULT_ACK_ACCEPTED` and exit 0. On Pi use
`wait "$C7_MOCK_PID"`. Then transfer its complete durable JSONL and adapt it within the
Backend's 45-second result/evidence window (Mac terminal B):

```sh
C7_COMMAND_ID=$(python3 -c 'import json; print(json.load(open("/private/tmp/hsmibot-c7/dispatch.json"))["commandId"])')
scp "${C7_SSH[@]}" \
  "hsmibot@hsmibot.tailefcec3.ts.net:/home/hsmibot/.local/state/hsmibot-c7-mock/command-${C7_COMMAND_ID}.jsonl" \
  /private/tmp/hsmibot-c7/mock-session.jsonl
chmod 600 /private/tmp/hsmibot-c7/mock-session.jsonl
python3 scripts/c7.py adapt /private/tmp/hsmibot-c7/c7.json \
  --input /private/tmp/hsmibot-c7/mock-session.jsonl
```

The retained original is `$HOME/.local/state/hsmibot-c7-mock/command-<commandId>.jsonl` on Pi.
It remains the consumed-command tombstone. Do not delete it or retry that command ID.
A partial copied log is rejected without creating the summary; transfer the completed
original again before the deadline. An already-published summary is never overwritten.

## Verification and stop / rollback

GO requires the actual four-message chain, Mock one-second execution and all common IDs,
an independent PostgreSQL snapshot **before** RESULT_ACK publication, SUCCEEDED run/task/step,
one receipt/result, one command/dispatch attempt, and the Mock-observed ACCEPTED ACK.
`GET /api/workflow-runs/{runId}` supplies existing HTTP status evidence. After another retry
interval, the runner verifies no duplicate dispatch and closes automatically.

Private state includes `attempt.json`, nonsecret `dispatch.json`, `db-before-result-ack.json`,
`mock-ready.json`, raw `mock-session.jsonl`, adapted `mock-evidence.json`, `go-evidence.json`,
`cleanup.json`, and `backend.log`. No tokens/passwords are printed. Console GO includes IDs
and settled outbox only. MQTT remains disabled by default outside this test harness.

On Mac, stop only the owned runner (PID/command checked):

```sh
python3 scripts/c7.py stop /private/tmp/hsmibot-c7/c7.json
```

SIGTERM, timeout, invalid readiness, failed start and other failures fence publications and
cancel the scoped run/command through the existing WorkflowRunService before closing Spring.
The persisted fixture scope also resolves an ambiguous create/start response. Cleanup is
idempotent and verifies no scoped QUEUED/DELIVERED command remains. Successful terminal
results are retained. A failed cancellation records CLEANUP_REQUIRED and never reports GO.

After SIGKILL, power loss or DB failure, do not restart with MQTT enabled. The unstarted
workflow remains QUEUED and production outbox cannot dispatch it; C7 also refuses an existing
attempt. After the DB is available, explicitly cancel through an MQTT-disabled Backend
context (this command starts a local Spring context, so requires live-session authorization):

```sh
python3 scripts/c7.py cancel /private/tmp/hsmibot-c7/c7.json
```

This uses the persisted fixture scope, existing authorization/state machine and C41 lock;
it never subscribes/publishes MQTT. Preserve the attempt, DB, logs and proof. Never reset,
truncate, drop, repair, edit history, delete markers/tombstones or retry an old command.
If no fixture scope was committed, stop and review the reserved attempt rather than invent IDs.

On Pi, stop only the Mock started in that shell:

```sh
kill -TERM "$C7_MOCK_PID"
wait "$C7_MOCK_PID"
```

No broker/container, ROS, Gateway, Agent or hardware action is part of rollback.

## Verification recorded

Attempt-02 preparation: **61 Java offline + 27 Python tests passed**, and **12 real PostgreSQL
tests passed**, with zero final failures/errors/skips. PostgreSQL tests actually ran; none is
counted as passed because it was skipped. Initial loopback socket tests were denied by the
sandbox; the complete regression cycle passed with loopback/PostgreSQL permissions. A final
Python-only recheck covers coordinator process isolation after review. The public C41 checks
are read-only; production service execution in these tests uses a separate retained schema.
The broader historical PostgreSQL suite and already-prepared-public bootstrap were not selected.
Raw empty-database V18 bootstrap remains the documented compatibility limitation.
Attempt-01 was a failed live session and is consumed. **No live attempt-02 was started.**
