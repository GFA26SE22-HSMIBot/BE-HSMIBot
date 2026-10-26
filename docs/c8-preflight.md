# C8 one-WAIT coordinated preflight — C8-LIVE NO_GO

Runtime-adapter starting HEAD `d242536622008c79132024937f9bfd19c37326f1`;
Robot launcher HEAD `2cb10262faff7060747d91398a734ca988cba530`.
Contract details and recovery: [handoff](c8-backend-handoff.md).

## Offline verification — Mac

Already approved pins only, disposable /private/tmp environment, no project/global/Pi installation.
This starts no service or live transport. The final strict check intentionally returns 2 because
Linux/deployment/full-suite coverage is incomplete; its selection still must pass.

```sh
(
set -eu
C8_DEPS_ROOT=$(mktemp -d /private/tmp/c8-final-deps-XXXXXX)
trap 'case "$C8_DEPS_ROOT" in /private/tmp/c8-final-deps-*) rm -rf -- "$C8_DEPS_ROOT";; esac' EXIT
python3 -B -m venv --without-pip "$C8_DEPS_ROOT/venv"
env -i PATH="$PATH" LANG=en_US.UTF-8 PIP_CONFIG_FILE=/dev/null TMPDIR="$C8_DEPS_ROOT" python3 -B -m pip --python "$C8_DEPS_ROOT/venv/bin/python" install --index-url https://pypi.org/simple --disable-pip-version-check --no-cache-dir --no-compile 'jsonschema==4.19.2' 'PyYAML==6.0.2' 'paho-mqtt==2.1.0'
env -i PATH="$PATH" PIP_CONFIG_FILE=/dev/null python3 -B -m pip --python "$C8_DEPS_ROOT/venv/bin/python" check
"$C8_DEPS_ROOT/venv/bin/python" -B scripts/c8.py offline > /private/tmp/c8-final-preflight-regression.log 2>&1
"$C8_DEPS_ROOT/venv/bin/python" -B scripts/c8_upstream.py --require-gateway > /private/tmp/c8-final-gateway-strict.log 2>&1
)
```

Verified selection: **119 Java + 55 Backend Python + 11 Agent + 107 Gateway PASS**, zero
failures/errors/skips. Gateway includes all 13 Paho transport tests and 14 launcher/collector tests.
Six Linux/owner-path and five deployment cases were not selected; test_journal.py is not exported.
Exact exclusions/dependencies: [verification summary](c8-upstream-verification.json).
`python3 -B scripts/c8.py check` verifies 50 entries/43 effective files then returns 2/NO_GO.
`run`/`cancel` without explicit activation remain blocked; `fenced` is historical/blocked. The real
operator executable and pinned SSH Channel now exist, with the activation gates below. Offline results
never grant execution permission.

## Minimum pre-run gates

Before separate live authorization: reviewed source pins, passing selected regressions, owner
disposition of incomplete Linux/deployment coverage, and provisioned inputs for the real bounded Backend runtime described below. Defaults deliberately
refuse; no config, approval, token, fixture or inspection SSH account is provisioned automatically. No Robot-side protocol/launcher change is shown necessary by the verified source.

After separate authorization, but **before COMMAND**:

- One Backend principal/advisory lock and isolated DB/run scope; current canonical V34–V39 history,
  checksums, no pending migration/reset, no C7 Mock, no reused IDs or historical schema changes.
- Current broker DNS/TLS/ACL/retained-message policy, exclusive credentials and DDS custody,
  synchronized UTC/expiring authority; credentials/config/journal stay with their existing owners.
- Exact reviewed ARM64 image/helpers/WAIT closure/CycloneDDS XML staged. Pin original full 64-character
  container IDs: benign ROS container retained; Gateway stopped, restart policy no and restart_count 0.
  Resolve historical abnormal exits with owners; do not infer current runtime state from old records.
- Fresh private evidence directory (must not exist yet), dedicated persistent state, known existing
  uid 10001 ACK inspector capability and owned collector-host paths. Verify bounded cleanup capability,
  not successful exits/ACKED before execution.
- Backend commits fresh tuple and exact integer CONDITION/WAIT duration_seconds=1; expiry remains valid.
  Robot owner enables only this tuple under approved authority. No terminal/MQTT CLI dispatch.
- During bounded startup: C8_OWNED_READY plus matching owned ready.json/helper, matching tuple,
  instance/PID/start/epoch and four readiness flags; exactly WAIT Agent + Gateway ROS graph,
  no /cmd_vel endpoints. Missing/stale/ambiguous readiness is NO_GO before delivery.

## Exact runtime activation — future authorized use only

No command in this section was executed in this implementation task. C8-LIVE remains **NO_GO**.
The executable is `com.hsmibot.c7.C8Runtime` on the existing operational harness classpath, reached
through `scripts/c8.py`; it is real process/HTTP/SSH code, not the simulated unit-test Channel.
No new endpoint or production transport is added. `C8Backend.main` delegates to this guarded main.

Inputs must be provisioned/reviewed outside Git **before** activation:

- Copy the non-secret shape from [runtime example](c8-runtime.example.json); it defaults enabled=false
  and invalid/empty ownership fields. Keep the filled config and all referenced files private, same-uid,
  external, 0600. The fresh `stateDirectory` must already exist, be empty/0700, and start hsmibot-c8-.
  Keep inputs, config and runtime logs outside that fresh attempt directory.
- Reference the existing canonical C41 DB properties, matched existing admin/bootstrap settings,
  provisioned MQTT principal hsmibot-backend-active and pinned CA/truststore; never paste secrets into
  config/argv/Git. DB URL/owner remain exactly the C7 canonical pair; Flyway is disabled and Hibernate
  validates. Existing active admin must match; startup never provisions a new admin under these gates.
- Supply a real, unexpired HSMIBot user access token from normal authentication in accessTokenFile.
  `/api/accounts/me` must match fixture.ownerAccountId; normal AccountEligibility/HouseAccess apply
  to every create/start/cancel/GET. The adapter never issues JWTs, invents principals, changes account
  eligibility or uses ADMIN to bypass House access.
- Supply an **already provisioned fresh isolated fixture**: authorized USER, House/robot and exactly
  one CONDITION/WAIT with legacy param_in `{"duration_seconds":1}`, timeout 120, retry count 0, and no
  prior runs for that workflow. Existing production create performs transport/House validation.
  This adapter does not create fixture accounts or alter old C7 definitions/rows. If no valid token
  and fresh accessible WAIT fixture exist, preflight remains NO_GO; approval does not authorize
  account/fixture repair or bypass Phase 5A validation. Definition IDs are inputs; run/step/command
  IDs are generated only by the one authenticated production create request.
- Pin original full container IDs, fresh nonexistent Pi evidence path, original journal path and
  the already-reviewed SSH host key (`SHA256:2lkrWt+kUrsahKl8umSyxPP1jIWCBvn37v/y9zSbyuQ`).
  Runtime uses BatchMode, strict ED25519 host-key checks, no reconnect/relaunch and no shell expansion
  of arguments. Hashes of 43 effective Robot files and 13 staged WAIT/helper/XML files must match.
- inspectionSshUser must be an **existing** non-root, non-hsmibot SSH account on that same pinned Pi,
  with uid exactly 10001 and read-only source/dependency/state access already approved by Robot owner.
  Preflight also imports the real observation module, checks jsonschema==4.19.2 and verifies state-directory
  uid/mode/readability without reading journal contents. Host hsmibot Python also needs that exact jsonschema
  pin for the launcher/collector. No dependencies are installed on Pi. Existence/access is not established
  by source exports. No account, credentials, sudo rule,
  Docker container or mount is created to work around this gate. If unavailable, report this precise
  deployment blocker and stop before IDs or launch. It runs only the existing post-stop inspector.

Run the approved offline suite first. Successful Java/Python/Agent/Gateway selections generate
`target/c7-classpath.txt` and `target/c8-offline.json`, containing a fingerprint of reviewed source,
source locks and actual compiled artifacts. Missing pins, failed tests, recompilation/source edits
or a stamp older than 24 hours prevent activation. The stamp is never a live approval.

Only after owners review all prerequisites, set the private config enabled=true and complete an
external 0600 approval using [approval shape](c8-approval.example.json). All booleans are **operator
attestations**, not inferred readiness or fake Robot observations: exclusive Backend/MQTT ownership,
publish ACL review, both owners ready, authority/image/DDS review and incomplete-test coverage
review/disposition. Runtime verifies actual connections/ownership observations separately. Approval
binds the exact config SHA256 and offline sourceFingerprint, with UTC at/expiresAt, maximum 15 minutes
and >180 seconds remaining on entry. Do not auto-fill booleans from offline test success. Obtain the
non-secret hashes without printing config contents:

```sh
python3 -B - "$C8_CONFIG" <<'C8_HASHES'
import hashlib,json,pathlib,sys
print('sourceFingerprint',json.loads(pathlib.Path('target/c8-offline.json').read_text())['fingerprint'])
print('configSha256',hashlib.sha256(pathlib.Path(sys.argv[1]).read_bytes()).hexdigest())
C8_HASHES
```

After separate preflight authorization, run the read-only current DB/history/lock, SSH source/staged
files/inspection-UID/UTC and TLS checks. No Backend listener, MQTT connection, IDs or Robot launch:

```sh
python3 -B scripts/c8.py preflight --config "$C8_CONFIG" --live-approved
```

A zero exit is explicitly PREFLIGHT_ONLY: MQTT authentication/SUBACKs and publish permission are
not proven by TLS alone. Publish ACL must be independently reviewed; do not test by sending COMMAND.
Then the separately authorized Backend run retains the same canonical DB advisory lock, starts the
existing production application on loopback, authenticates the user, obtains actual production MQTT
CONNACK/subscription readiness, creates the fresh queued tuple once and waits up to 45 seconds:

```sh
python3 -B scripts/c8.py run --config "$C8_CONFIG" --live-approved
```

Its private log is next to config: `<state-directory-name>-run.log`; no token/password is in argv.
Inspect only the actual public tuple/expiry in `<stateDirectory>/c8-handoff.json`. ARMED is recorded
in the private log only after actual authentication, DB queue checks and MQTT readiness; it is not
permission to dispatch. The Robot owner admits **that tuple** and confirms both owners remain ready.
Use a second terminal to request the single launch (copies genuine IDs/session from that handoff):

```sh
python3 -B scripts/c8.py launch --config "$C8_CONFIG" --live-approved
```

`request-launch.json` is an internal operator release, **not Robot readiness**. It is private,
CREATE_NEW, tuple/session-bound, <10 seconds old, and requires >40 seconds command lifetime. Backend
checks unchanged unexpired approval and queue before starting the 60-second window. It starts the
Robot launcher once; only C8_OWNED_READY + native matching ready.json/helper can start the workflow.
No manual concurrent Pi launch, MQTT CLI publication, fixture reuse, retry or second cleanup owner.

The runtime calls existing authenticated HTTP POST create/start/cancel and GET terminal endpoints;
it observes production outbox/inbox/wire calls, never publishes via an alternate MQTT client.
Production prepare commits before COMMAND; real receive commits before RESULT_ACK. Actual private
payloads are command.json/result.json/ack.json. The channel copies those exact bytes to private
backend-command.json/backend-result.json/backend-ack.json in Pi evidence, obtains the existing
read-only ACK summary as uid 10001, writes journal-inspection.json as the evidence owner, and runs
the unchanged collector. All post-stop transfer/inspection/collection shares a 10-second bound.
Local c8-robot-run.json/c8-robot-collector.json preserve actual returned native bodies. Acceptance
requires actual native evidence plus independent authenticated terminal GET; c8-acceptance.json
never sets c8LiveGo=true. No result/ACK/exits are fabricated or required before authorization.

Normal interruption: Ctrl-C the **retained foreground run**, which forwards SIGTERM to its exact
Java child. Its shutdown hook fences/cancels the Backend scope and sends one owned STOP, awaiting
that same launcher. It never signals Robot PIDs or containers itself. If the Backend died or cleanup
was uncertain, wait for it to exit, retain a fresh valid approval/token and run scoped recovery:

```sh
python3 -B scripts/c8.py cancel --config "$C8_CONFIG" --live-approved
```

Recovery takes the same canonical lock, checks history, boots MQTT-disabled with migrations disabled,
resolves only the persisted c8-scope.json workflow, uses authenticated cancellation and verifies the
command fence. It intentionally does not run the normal active-runtime/no-pending gate that would
block recovery of its own run. Output BACKEND_FENCED_ROBOT_UNVERIFIED never proves native shutdown.
Do not restart the Robot launcher, replay COMMAND, clear broker sessions, delete journal/locks/state,
reuse the consumed attempt or substitute C7 cancellation. Native timeout/uncertainty requires the
original Robot owner's reconciliation under the existing runbook.

## One coordinated future attempt — commands are NOT authorized here

Do all staging, approval, identity pinning and configuration work **before** starting the 60-second
launcher window. Backend commits the fresh queued tuple first; starting a workflow is deferred until
owned readiness. Bind each variable below to genuine committed/owned values, never examples.
The Backend adapter owns the one production start/publication. The exact Mac activation and rollback
commands below replace the former missing runtime binding; the Pi launcher/helper syntax stays unchanged.

1. Mac: reserve the fresh isolated attempt, hold canonical DB/Backend singleton custody, prepare the
   queued production command and install the one-shot guard/actual payload export hooks. Persist the
   genuine handoff. Robot owner admits only its tuple. `run` waits for the one-shot `launch` request before
   invoking the Robot launcher; this waiting period is outside the 60-second Robot window.
2. Pi owner, authoritative repo `/home/hsmibot/GFA26SE22-HSMIBot`: the Backend invokes **once** through its pinned, retained
   SSH channel (do not also run this manually). The adapter starts its conservative Mac-local 60-second timer **before invocation**:

```sh
PYTHONPATH=ros2_ws/src/robot_mqtt_gateway python3 -B ops/mqtt/c8_run.py run --live-approved --ros-container "$C8_ROS_ID" --gateway-container "$C8_GATEWAY_ID" --ids "$C8_COMMAND_ID" "$C8_WORKFLOW_RUN_ID" "$C8_STEP_RUN_ID" --evidence-dir "$C8_EVIDENCE_DIR"
```

3. Launcher owns Agent startup/observer/Gateway start. Agent startup has one shared 10-second window,
   then Gateway ready has a capped 10-second window. Do not manually launch a second Agent/observer
   or reset the total deadline. Mac requires the exact C8_OWNED_READY line, owned before/agent/owners
   artifacts and matching ready.json, then a fresh identity-pinned native helper result:

```sh
docker exec -u 10001 "$C8_GATEWAY_ID" python3 -B /tmp/c8-observe.py ready --directory /tmp/c8-observation --ids "$C8_COMMAND_ID" "$C8_WORKFLOW_RUN_ID" "$C8_STEP_RUN_ID" --instance "$C8_GATEWAY_INSTANCE"
```

4. Mac: only after those checks, start the queued workflow once via production WorkflowRunService.
   Backend requires >10 seconds remaining at start and >2 seconds of command lifetime at publication,
   as well as its conservative total deadline. Pi helper alone compares Pi monotonic age ≤7 seconds;
   Mac uses its own monotonic timer/capture ages. Never subtract host monotonic clocks. Require unchanged
   identity/epoch, current readiness and custody throughout the existing ≤20-second result wait.
   Capture raw actual COMMAND, inbound STEP_RESULT and post-commit published RESULT_ACK in private
   immutable command.json/result.json/ack.json. Confirm canonical terminal run/task/step and receipts.
5. Close further dispatch. Request STOP once through the same owner before the observation deadline.
   Exact write operation below illustrates the adapter's owned-file primitive; it must run on the
   evidence directory's host after custody verification, not on a guessed Mac mirror:

```sh
python3 -B - "$C8_EVIDENCE_DIR/request-stop" <<'STOP_REQUEST'
import os, sys
fd = os.open(sys.argv[1], os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
try:
    assert os.write(fd, b'STOP\n') == 5
finally:
    os.close(fd)
STOP_REQUEST
```

6. Await the **original launcher** and its run.json; no competing normal Docker stop/Agent down.
   Cleanup is after the observation window, with a separate Backend wait ≤70 seconds. Missing/nonzero
   launcher exit, primary_failure or cleanup_failures means unverified. Retain all original artifacts.
   Existing state owner uid 10001 performs the post-stop read-only inspector (no journal transfer):

```sh
umask 077
PYTHONPATH=ros2_ws/src/robot_mqtt_gateway python3 -B ops/mqtt/c8_observe.py acked --directory "$HSMIBOT_C8_STATE_DIR" --namespace 'hsmibot.tailefcec3.ts.net:8883/hsmibot/v1' --ids "$C8_COMMAND_ID" "$C8_WORKFLOW_RUN_ID" "$C8_STEP_RUN_ID" > "$C8_JOURNAL_INSPECTION_FILE"
```

7. The owned channel retains/transfers **only actual evidence**, verifies bytes/private permissions,
   and uses absolute paths valid on the collector host. Copies must be owned by the collector uid
   (native private_path checks uid/mode); keep original state/artifacts untouched. Filenames/wrappers are not imposed by Robot:
   all three Backend files are raw MQTT bodies. Inspector+collection/necessary transfer is bounded by
   10 seconds after confirmed cleanup. The channel runs the existing inspector as the configured,
   already-provisioned uid-10001 SSH account, transfers only its stdout summary, and invokes collect
   as hsmibot against private files in the original evidence directory. No sudo, journal transfer,
   account provisioning or permission change is attempted. Collector command (channel-owned):

```sh
PYTHONPATH=ros2_ws/src/robot_mqtt_gateway python3 -B ops/mqtt/c8_run.py collect --evidence-dir "$C8_COLLECTOR_EVIDENCE_DIR" --backend-command "$C8_BACKEND_COMMAND_FILE" --backend-result "$C8_BACKEND_RESULT_FILE" --backend-ack "$C8_BACKEND_ACK_FILE" --journal-inspection "$C8_JOURNAL_INSPECTION_FILE"
```

Acceptance, only during/after this attempt: actual four MQTT messages and immutable Backend receipts,
real ROS WAIT StepResult/mapping, durable ACKED/hash/fingerprint, exact Agent observed/reaped exit 0,
Gateway clean shutdown, collector event robot_evidence_complete=true, and independent Backend owner
canonical terminal GET. Collector deliberately reports backend_database_success_verified=false and
c8_live_go=false; STOP is never success evidence. None of these post-run results is pre-run permission.

On any failure: fence publication, cancel only the unique Backend scope if reachable, send STOP once
and await original-owner cleanup, preserve primary plus cleanup failures and all evidence. Backend
termination must not trigger a replacement launch/dispatch. If STOP/exit/ACKED remains uncertain,
reconcile under separate owner authority with MQTT disabled and original identities. Never retry the
same command, delete journal/WAL/locks, fabricate missing files, or replay C7 as rollback. Leave staging
disabled only through its authorized owner after confirmed shutdown. **C8-LIVE remains NO_GO.**
