> Historical v39 reference. The current implementation is [Mission-only MQTT v2](mission-only-runtime.md); these v1 activation instructions are not valid for the current code.

# C8 academic one-WAIT preflight — C8-LIVE NO_GO

Backend starting HEAD `1b095a71e88b2d7734ca0f604712e37ea8a7daa2`;
Robot launcher HEAD `0ddbe4a36f83249d6b5d12db03b030fa5ccebaa7` (reviewed startup/exit repair).
This revision uses the existing `hsmibot` SSH login and **manual post-run ACKED verification**.
No dedicated inspector SSH account, hardcoded SSH fingerprint, custom known-host file or per-command
SSH allowlist is required. Standard SSH `BatchMode=yes` and `StrictHostKeyChecking=yes` remain:
use the operator's existing trusted host entry/key/agent. Never disable host authentication.
Source/staged WAIT hashes, TLS, authority, authenticated HTTP and one-shot dispatch remain required.

## Offline source repair at d5984e4

The current launcher pin is `d5984e4e6a2892d3eaad18246d7824b3c46f1a77`.
Keep the original nine-file launcher export unchanged. Its sibling directory
`<launcher-source>-offline-support` supplies exactly three same-commit, SHA256-locked files:
Gateway `__main__.py`, `docker/robot-mqtt-gateway.Dockerfile`, and its `.dockerignore`.
The first replaces the stale spin-based lifecycle source; the other two are real build-test inputs.
All twelve paths are verified before upstream imports; missing or altered source blocks the run.
No Robot runtime/test source is patched or synthesized. Pass the current export explicitly:

```sh
/private/tmp/hsmibot-c8-pinned-venv/bin/python -B scripts/c8.py offline --launcher-source /private/tmp/hsmibot-c8-attempt3-launcher-source
```

Latest official run: exit 0, **125 Java + 72 Backend Python + 11 Agent + 113 Gateway PASS**,
zero failures/errors/skips in selections. Both previously failing tests are selected and pass.
The official path generated `target/c8-offline.json`; Python and Java fingerprints match.
The previously documented unavailable Linux/deployment cases remain limitations, not new skips.
No live operation or database/private-configuration change is part of this repair.

## Offline verification

```sh
python3 -B scripts/c8.py offline
```

Use an existing isolated interpreter with jsonschema==4.19.2, PyYAML==6.0.2 and
paho-mqtt==2.1.0 for the complete selection. Do not install dependencies implicitly. A complete
passing selection writes target/c7-classpath.txt and target/c8-offline.json; the source/compiled
fingerprint must match and be <24h old for activation. No stamp is live permission.
Current attempt-2 coordinator revision: **125 Java + 71 Backend Python + 11 Agent + 109 Gateway PASS**,
plus **3 entrypoint shell tests PASS**, zero failures/errors/skips in selections. Source/compiled fingerprint
verified, liveApproved=false. Previously approved pinned disposable environment was recreated,
versions/pip check verified and environment removed. Logs: /private/tmp/c8-attempt2-{java,python-verified,upstream}.log. The new bounded-spin Agent test requires Linux /proc and its real isolated owner lock; it is explicitly excluded on Mac. Native exit evidence remains mandatory.
Six Linux owner/pidfd cases, five deployment tests and unexported test_journal.py remain documented
coverage limitations in [verification](c8-upstream-verification.json). Robot owner must disposition
these for the actual staged environment; no test exemption replaces current readiness/exit checks.

## Attempt 3d: consumed workflow, not a Robot launch failure

The retained 3d receipts show preflight exit 0, then Backend exit 2 with
`C8_FRESH_WORKFLOW_SCOPE_REQUIRED`. Its configuration selected Workflow 7, already consumed by
3b's genuine tuple 5/5/5. No 3d handoff, admission or launch receipt exists. A new empty local
state directory does not make a used workflow definition unused. Preserve attempts 3/3b/3c/3d,
tuple 5 and all history; never delete rows or retry those scopes.

Preflight and run now perform a bounded SELECT under the canonical ownership lock before
Backend boot or attempt reservation. The existing post-boot fixture guard remains. The coordinator
reports the Backend's fixed error code from private failure evidence/logs rather than masking it
as a missing handoff; it never prints arbitrary diagnostic text or retries a command.

The next attempt requires a separately provisioned unused single-WAIT definition, a fresh private
attempt scope/config, genuine current JWT and renewed config/source-bound owner approval. No such
fixture write or private configuration change is performed by this repair. Refresh the verification
stamp through the official offline command after source edits; do not hand-edit the old fingerprint.

For manual execution after those inputs are reviewed, supply the **new** private configuration path
at the local prompt. The coordinator performs its own preflight; do not run a separate preflight
first with the same log scope, because the retained logs are deliberately create-once.

```sh
cd /Users/thanhnh/MyComputer/CapstoneFa26/BE-HSMIBot
TMPDIR=/private/tmp /private/tmp/hsmibot-c8-pinned-venv/bin/python -B scripts/c8.py offline --launcher-source /private/tmp/hsmibot-c8-attempt3-launcher-source
# Only after the new unused fixture, fresh scope, token and source-bound approval are ready:
read -r C8_NEXT_CONFIG
python3 -B scripts/c8_once.py --config "${C8_NEXT_CONFIG:?new reviewed private config required}" --launcher-source /private/tmp/hsmibot-c8-attempt3-launcher-source --live-approved
```

The readiness, expiry, one-shot dispatch, STOP and manual ACKED/collector requirements below remain
mandatory. This is an operator procedure, not authorization to reuse a failed attempt.

## Attempt 3F source-pin alignment

3F stopped in source-contract preflight: the reviewed lock/Pi HEAD was
`374e2df87e40640a45d5cb1d0b562d232600b14e`, while the Java adapter still sent `d5984e4`.
Its local state remained empty, with no handoff/admit/launch receipt. Keep the 3F coordinator,
configuration and logs; do not replay that scope. Workflow 9 must be checked unused again before
any future create, rather than assumed consumed or assumed fresh.

Both CLI diagnostics and the Java source proof now obtain the commit from the fingerprinted
launcher lock. Strict remote HEAD/file checks remain. The Backend's owned-ready probe uses the
same 3-second bound as the reviewed Robot launcher; its existing startup/60-second deadlines
are rechecked after the call and never reset. Latest official offline selection: **134 Java +
76 Backend Python + 11 Agent + 113 Gateway PASS**, no failures/errors/skips in selections.

A new operator attempt needs a fresh scope, normal-login token, current authority/owner reviews
and approval bound to the newly generated offline fingerprint. The old pasted 3F block hardcodes
an earlier fingerprint and old paths; it must not be rerun. Preparation of a new script is not
live permission or an observed successful E2E.

## Attempt 3G: successful exchange followed by a local verification error

3G's original artifacts contain tuple 7/7/7, COMMAND, STEP_RESULT/SUCCEEDED and
RESULT_ACK/ACCEPTED. Its native run has no primary/cleanup failures and both processes exited
cleanly. Independent read-only canonical reconciliation confirmed Command 7 ACKED with one
publication, Workflow 9's run/task/step SUCCEEDED and both immutable inbox receipts.
The original CLI NO_GO must remain unchanged in historical evidence.

The final runtime check reread c8-handoff.json: production LongNode IDs became IntNodes on JSON
parse, and strict Jackson node equality incorrectly raised C8_NATIVE_SCOPE_MISMATCH for equal
values. The fixed check validates the WAIT command and compares the complete sorted JSON;
changed IDs/session/content and fractional IDs still fail. No MQTT/result/ACK is synthesized.
Regression tests cover the actual serialized-file round trip and mismatched/fractional IDs.

Final acceptance is **C8_E2E_PASS** for this single WAIT-only slice. The Pi operator completed
the locally authorized UID-10001 read-only inspection: tuple 7/7/7 is durably ACKED with a
SUCCEEDED result. The native collector returned robot_evidence_complete=true and exit 0;
an independent offline rerun against copied actual evidence matched that result. Agent and Gateway
both exited with code 0. The collector's backend_database_success_verified=false is intentional:
the independent canonical Backend reconciliation supplies that separate proof.

The separate acceptance report is
`/private/tmp/hsmibot-c8-auth-LHOcWc/attempt3g-postrun-evidence/acceptance-reconciliation.json`;
it records the original CLI error and evidence hashes without replacing historical artifacts.
Do not replay 3G or Workflow 9, or create a replacement c8-manual-evidence-pending.json to hide
the CLI error. No new live attempt was executed during this post-run reconciliation.

## Minimum prerequisites, before starting the attempt

- Mac Backend owner: canonical C41 DB/owner, existing matching admin, V1–V39 checksums (V38/V39
  included), no migration; no competing Backend, active run, QUEUED/DELIVERED command or C7 Mock.
  Adapter holds the canonical advisory lock. Review exclusive MQTT principal and publish ACL.
- Valid existing MQTT/TLS inputs, current UTC skew <2s, unexpired authority, reviewed stopped
  restart-disabled Gateway and original full 64-hex container IDs. Only isolated WAIT closure,
  CycloneDDS Domain 78, exactly Agent + Gateway, no /cmd_vel/motor/Nav2/camera/sensor participants.
- Robot owner: source HEAD/hashes and staged 13 WAIT/helper/XML files, bounded launcher cleanup,
  fresh nonexistent evidence directory and original persistent journal state path. Existing normal
  hsmibot SSH/Docker access for launcher/readiness only. No competing cleanup/launcher.
- A locally authorized Pi operator can later run the existing read-only `acked` inspector **as the
  journal's existing UID 10001**, without changing permissions or transferring the journal. This
  may use existing local sudo authorization; it does not require a UID-10001 login/SSH account.
  If that local access is unavailable, establish an owner-approved method before dispatch; no PASS
  can be claimed from published RESULT_ACK alone. Do not grant a new SSH login as a workaround.
- Genuine normal user JWT and a fresh authorized WAIT fixture, described below. Actual run/step/
  command IDs are generated only by the production authenticated create request, never entered manually.

## Authentication and fixture: existing functionality, no JWT forging

Use the focused [staging fixture preparation commands](c8-fixture-prep.md): seven isolated inserts
only after explicit approval, existing verified USER/password, then genuine normal login/token capture.
The tool adds no production endpoint and starts no service.

Simplest: use an **existing ACTIVE, email-verified USER with a known password**, already OWNER of
an isolated House/robot/fresh WAIT definition; normal POST `/api/auth/login` supplies the access JWT.
New local accounts require normal register + real email OTP verification before login; normal Google
login is also supported but does not provision a robot/WAIT fixture. ADMIN cannot bypass House access.
C7's generated verified accounts have no password and are not a login provisioning solution.

Source boundary: WorkflowDtos.StepWrite and WorkflowService.write do not expose/set legacy param_in;
C7Fixtures explicitly sets it via repository and creates robot/account rows. The current public API
cannot completely provision this fixture. Do **not** claim a staticConfig-only definition is sufficient,
reuse a C7 run or change account/password/param_in directly during this attempt. The minimum input
is an already authorized, unused fixture with param_in exactly `{"duration_seconds":1}`, one enabled
CONDITION/WAIT, timeoutSeconds=120, retryCount=0. DRAFT is accepted by production run creation;
activation is NAVIGATE-only. If no such fixture exists, fixture provisioning remains a separate explicit
Backend owner task; the separately guarded staging-only provisioner can insert the missing isolated definition
only after explicit approval. It cannot repair accounts or bypass authorization.

Future token capture (only after authorization): C8_LOGIN_REQUEST is an existing external 0600
normal login JSON, C8_AUTH_BASE is the existing matching staging issuer's HTTPS or loopback base URL,
and C8_ACCESS_TOKEN_FILE is a fresh external destination matching accessTokenFile in config. None
is supplied by this document. Run in a shell with pipefail; do not print the response or use curl -v.
Stop the normal issuer Backend before the C8 adapter takes exclusive ownership.

```sh
set -o pipefail
umask 077
curl --fail --silent --show-error -H 'Content-Type: application/json' -H 'X-Client-Type: mobile' --data-binary @"$C8_LOGIN_REQUEST" "$C8_AUTH_BASE/api/auth/login" |
python3 -B -c 'import json,os,sys; t=json.load(sys.stdin)["data"]["accessToken"]; assert isinstance(t,str) and t and "\n" not in t; f=os.open(sys.argv[1],os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW,0o600); os.write(f,t.encode()); os.close(f)' "$C8_ACCESS_TOKEN_FILE"
```

The adapter rechecks `/api/accounts/me` against fixture.ownerAccountId, and all existing
AccountEligibility/HouseAccess guards on create/start/GET/cancel. Token expiry must cover the run.
No auth server/token/fixture was accessed or provisioned in this offline task.

## Single-command coordination (attempt 2)

Complete operator sudo authorization, renewed authority, unused definition, normal-login token,
source-bound approval and all owner reviews **before** invoking the coordinator. No operator entry
is required in the 45-second ARMED interval. The actual reviewed repair export must be retained
outside Git; pass it explicitly because the older default launcher export is superseded.

For the approved second attempt, the private configuration references Account 6, House/Robot 5,
Workflow/Task/Step definition 6/6/6. Runtime IDs are still generated only by production. The previous
canceled tuple 3/3/3 and all historical evidence remain untouched. The operator-approved three-row
insert is a separate one-time provisioning operation; this command never provisions definitions.

```sh
python3 -B scripts/c8_once.py --config /private/tmp/hsmibot-c8-auth-LHOcWc/c8-runtime.attempt2.json --launcher-source /private/tmp/hsmibot-c8-attempt2-launcher-source --live-approved
```

`c8_once.py` first verifies existing noninteractive UID-10001 configuration admission access,
current authority, idle ROS, healthy existing Broker and exact stopped Gateway. It then calls the
unchanged `preflight`, `run`, and `launch` entrypoints. Admission updates only enabled/expected IDs
in the actual mounted configuration, under a file lock, using the genuine fresh handoff. It does
not start a second launcher, publish MQTT or implement Robot readiness. Owned readiness, dispatch,
result/ACK export, canonical GET and STOP remain the committed adapter's responsibility.

The coordinator creates an atomic private audit directory adjacent to the configuration before
starting; an existing directory fences replay. Failure is not permission to delete it or rerun.
On exit it disables the Mac configuration. Only after the exact Gateway is stopped does it disable
its matching admission, retaining IDs/evidence. Cleanup errors cannot become success. It reports
`C8_E2E_WAITING_MANUAL_EVIDENCE` only after actual exports and the adapter's terminal/cleanup
record pass; the manual Pi ACKED inspection and collector below are still required for final PASS.

The two-terminal interfaces below remain available for independently reviewed operation; do not
use them in parallel with the coordinator. If interrupted, preserve its receipts and the native
state. Cancellation reconciliation uses that same consumed scope, never another `run` invocation.

## Mac: configuration, approval and one attempt

Use [runtime shape](c8-runtime.example.json), enabled=false by default. Fill actual existing inputs
outside Git: same-UID 0600 config/referenced files; empty external 0700 hsmibot-c8-* stateDirectory;
private inputs/logs outside that directory. Set C8_CONFIG to that actual config path. No knownHosts
or inspectionSshUser property is needed. Existing DB/bootstrap, MQTT credentials and CA/truststore
remain references; never copy their contents into commands/docs. Both owners review all prerequisites
before setting enabled=true and completing [approval](c8-approval.example.json): exact config/source
hash, UTC at/expiresAt (≤15 minutes, >180s left), all eight owner attestations true. Approval does
not assert observed readiness or post-run success.

```sh
python3 -B - "$C8_CONFIG" <<'C8_HASHES'
import hashlib,json,pathlib,sys
print('sourceFingerprint',json.loads(pathlib.Path('target/c8-offline.json').read_text())['fingerprint'])
print('configSha256',hashlib.sha256(pathlib.Path(sys.argv[1]).read_bytes()).hexdigest())
C8_HASHES
python3 -B scripts/c8.py preflight --config "$C8_CONFIG" --live-approved
```

Preflight reads current DB/history/ownership, verifies SSH source/stage/UTC and TLS. It starts no
Backend/MQTT/Robot process and creates no IDs. TLS alone does not prove MQTT auth/SUBACK/publish ACL.
Only after preflight passes and both owners approve, Mac terminal A:

```sh
python3 -B scripts/c8.py run --config "$C8_CONFIG" --live-approved
```

This boots the actual production Backend on loopback with migrations disabled, validates fixture,
authenticates, obtains MQTT CONNACK/subscriptions, commits one genuine queued tuple, writes
stateDirectory/c8-handoff.json and prints ARMED in the private log beside config
(`<stateDirectory basename>-run.log`). It waits ≤45s for release **outside** the Robot window.
Robot owner admits only that tuple using the existing Robot runbook/config process. Do not guess IDs
or launch manually. If that review cannot finish in 45s, stop; no re-run/replay of consumed scope.

Mac terminal B, only after both owners and tuple admission are ready:

```sh
python3 -B scripts/c8.py launch --config "$C8_CONFIG" --live-approved
```

This creates one fresh (<10s), session/tuple-bound release and requires >40s command lifetime.
The adapter alone invokes c8_run.py run with original full IDs, actual tuple and evidence path.
It anchors a conservative local **single 60s deadline before SSH invocation**, including startup;
10s Agent/Gateway startup windows do not reset it. C8_OWNED_READY plus owned ready.json and native
same-Pi ≤7s snapshot validation are mandatory. IDs/instance/PID/start/epoch, MQTT/ROS/authority/clock
must match. Backend requires >10s at start, >2s lifetime at publish, one dispatch, no retry, ≤20s result
wait. Mac/Pi monotonic clocks are never subtracted. Real receive commits before real RESULT_ACK.

After the actual exchange and canonical authenticated terminal GET, adapter requests `STOP\n` once,
waits ≤70s for original launcher cleanup, checks original run.json identity/no failures, and transfers
only actual command.json/result.json/ack.json as backend-command.json/backend-result.json/backend-ack.json
into the Pi evidence directory (≤10s transfer bound). No second cleanup owner or journal access.
Mac records c8-robot-run.json and c8-manual-evidence-pending.json with backendTerminalVerified=true,
robotEvidenceVerified=false and c8LiveGo=false. Output **C8_AWAITING_MANUAL_ACKED_AND_COLLECTOR;
NOT_FINAL_PASS** means Backend terminal/cleanup were verified but final acceptance is still pending.
Exit 0 is not C8 PASS. Missing ACK/export, cleanup/transfer error or uncertain dispatch stays failure.

## Pi: manual post-run acceptance, outside the observation window

Run only after the original launcher exited cleanly and the adapter transferred all three bodies.
Use the existing locally authorized operator, not a new SSH account. C8_EVIDENCE_DIR and
HSMIBOT_C8_STATE_DIR must be the actual config paths; tuple is read from original run.json:

```sh
cd /home/hsmibot/GFA26SE22-HSMIBot
umask 077
read -r C8_COMMAND_ID C8_WORKFLOW_RUN_ID C8_STEP_RUN_ID < <(python3 -B -c 'import json,sys; n=json.load(open(sys.argv[1])); assert n["primary_failure"] is None and n["cleanup_failures"]==[]; print(*n["ids"])' "$C8_EVIDENCE_DIR/run.json")
```

When the operator has **existing local sudo authorization**, the exact invocation below uses UID
10001 without provisioning an account or changing file permissions. `inspect_ack` itself enforces
same-UID private paths, exclusive stopped-writer lock, immutable read-only SQLite and clean WAL.
Do not substitute root: its same-UID check would fail. If sudo authorization/source access is absent,
stop at pending and ask the Robot owner for a locally authorized method; no permission workaround.
Redirection is by the hsmibot evidence owner, so UID 10001 need not access the evidence directory.

```sh
( set -eu; set -o noclobber
  sudo -u '#10001' -- env PYTHONPATH=/home/hsmibot/GFA26SE22-HSMIBot/ros2_ws/src/robot_mqtt_gateway python3 -B /home/hsmibot/GFA26SE22-HSMIBot/ops/mqtt/c8_observe.py acked --directory "$HSMIBOT_C8_STATE_DIR" --namespace 'hsmibot.tailefcec3.ts.net:8883/hsmibot/v1' --ids "$C8_COMMAND_ID" "$C8_WORKFLOW_RUN_ID" "$C8_STEP_RUN_ID" > "$C8_EVIDENCE_DIR/journal-inspection.json"
  PYTHONPATH=ros2_ws/src/robot_mqtt_gateway python3 -B ops/mqtt/c8_run.py collect --evidence-dir "$C8_EVIDENCE_DIR" --backend-command "$C8_EVIDENCE_DIR/backend-command.json" --backend-result "$C8_EVIDENCE_DIR/backend-result.json" --backend-ack "$C8_EVIDENCE_DIR/backend-ack.json" --journal-inspection "$C8_EVIDENCE_DIR/journal-inspection.json" > "$C8_EVIDENCE_DIR/collector.json"
)
```

Any nonzero result remains unverified; preserve failed/partial evidence and do not overwrite/replay.
Successful collector must report C8_ROBOT_EVIDENCE_CORRELATED, exact tuple and
robot_evidence_complete=true. It verifies actual ROS WAIT event, ACKED command fingerprint/result
hash, matching Agent observed/reaped exit 0, Gateway shutdown and original ready/run artifacts.
It deliberately leaves backend_database_success_verified=false and c8_live_go=false. Final manual
PASS requires that real successful collector **and** the matching Mac pending record's independent
canonical authenticated terminal GET verification, actual four-message receipts and original artifacts.
No local JSON edit changes acceptance. Post-run ACKED/exits are evidence, not pre-run permission.

## Rollback

Ctrl-C the retained Mac run: Python forwards SIGTERM to its exact Java child; hook fences/cancels scope
and requests STOP once, awaiting the original launcher. If Backend already died, wait for exit then
use fresh valid approval/token with the same consumed config/scope:

```sh
python3 -B scripts/c8.py cancel --config "$C8_CONFIG" --live-approved
```

Recovery boots MQTT-disabled, takes canonical lock/checks history, cancels only persisted scope and
reports BACKEND_FENCED_ROBOT_UNVERIFIED. Robot owner reconciles original launcher/containers under
the Robot runbook; normal cleanup remains launcher-owned. Never relaunch, replay commands, delete
journal/WAL/locks/evidence, reset C7 or claim exit from a STOP request. Robot owner restores disabled
Gateway config only after confirmed shutdown. **C8-LIVE remains NO_GO until current pre-dispatch gates pass.**
