# C8 Backend ↔ bounded Robot launcher handoff — 2026-10-27

**Offline adapter aligned; C8-LIVE NO_GO.** Backend starting commit:
`d242536622008c79132024937f9bfd19c37326f1`, branch `feat/mqtt-robot-integration`.
Robot launcher commit: `0ddbe4a36f83249d6b5d12db03b030fa5ccebaa7`.
The initial adapter implementation was offline. Attempt-2 preparation subsequently used explicitly authorized strict SSH, existing idle staging services and exactly three approved definition inserts; no attempt-2 MQTT command is implied by these preparation records.
Production MQTT, migrations and C7 source/evidence are unchanged. See the single coordinated
[preflight/execution sequence](c8-preflight.md).

## Source review and precedence

All Robot source remains outside Backend Git. The original exports are under `../C8-robot-source-handoff/`; the newest reviewed nine-file repair layer is `/private/tmp/hsmibot-c8-attempt2-launcher-source`.
The authoritative repository is `GFA26SE22-HSMIBot`; `../HSMIBot` is not authoritative.

| Export | Supplied commit | Files | Archive verification |
| --- | --- | --- | --- |
| `source` | `d4bb6548e174a83a2790923e0ade2aa4ae7aa1c3` | 27 | SHA256 `591ebc58091d869612cface04e110b983b1543f24a8d76f4a176f7abe88e4834` |
| `agent-supplement-source` | same base | 11 | SHA256 `8fcb234177520c6c7aa01b9c743363c8a92a0b52751dca5e7125450509aff5de` |
| `observation-source` | `3785029b1d63d8b1bbbddebf7e98803b89bdae22` | 8 | SHA256 `4803f74764475e4641eb9a45f74a2659c5f5a17595ae4bcda85e8b3d7b19df7c` |
| newest repair launcher layer | `0ddbe4a36f83249d6b5d12db03b030fa5ccebaa7` | 9 | Allowlisted Git archive fetched through approved strict SSH; archive and individual hashes in `c8-launcher-source-lock.json` |

Original export commit association is operator-supplied provenance. The newest nine-file layer
was read from the actual verified Pi Git HEAD. Its lock lists the exact paths/hashes: launcher,
owner helper, runbook, entrypoint, WAIT Agent and four upstream test files. It supersedes changed
older files. There are **55 supplied entries, 44 effective files**.
`verify_launcher()` checks all inventories, hashes, source content and overlay dependencies before
running tests. Review rejects symlinks, unexpected/oversized files, unsafe archive members, private-key
blocks, JWTs, credential URLs and nonempty sensitive-named literal assignments. No secrets were copied.

Upstream tests use a temporary merged copy, newest layer last, with the actual Backend MQTT schema
at the upstream test's reference path. Source schema bytes must match; no absent Robot deployment
files are synthesized. An audit guard blocks sockets, process startup, /proc, devices and private
runtime locations. Tests use synthetic temporary state, never the actual Gateway journal.

## Attempt-2 coordination

`scripts/c8_once.py` is a small operator wrapper over the existing production-backed C8 adapter.
It verifies current authority and existing admission privilege before starting the Backend, admits
only its fresh committed tuple once under the configuration lock, then calls the existing launch
release. No new MQTT/ROS transport or readiness producer is introduced. Native owned readiness,
60-second total deadline, post-commit ACK, canonical GET and launcher-owned STOP are unchanged.
Atomic local scope/audit fencing and exact matching stopped-Gateway disable prevent blind replay;
actual ACKED/collector evidence remains mandatory. See the single-command procedure in preflight.
The reviewed Robot repair fixes unset-variable ROS setup and bounded idle Agent signal handling;
production MQTT/schema and C7 remain unchanged. Selected regressions: 125 Java, 71 Backend Python,
11 Agent, 109 Gateway and 3 shell tests pass. The new Linux-only bounded-spin test is documented
as unexecuted on Mac; actual native observed/reaped zero exit is required regardless of test coverage.

## Verified Robot ↔ Backend interface mapping

Robot references below are repository-relative, taking the latest export for each file.
`G/` denotes `ros2_ws/src/robot_mqtt_gateway/robot_mqtt_gateway/` and
`A/` denotes `ros2_ws/src/robot_agent/robot_agent/`.

| Interface | Verified Robot source | Backend binding |
| --- | --- | --- |
| Bounded launch | `ops/mqtt/c8_run.py:Run._execute,main` | Exact `run --live-approved --ros-container ID --gateway-container ID --ids command workflow step --evidence-dir DIR`; distinct full 64-character IDs, fresh absolute private directory. Launcher owns Agent/Gateway startup/cleanup and dispatches no MQTT. |
| Owned artifacts | `Run.save,_execute` | `before.json`, `agent-owner.json`, `owners.json` bind original ROS ID/start, stopped Gateway ID/restart policy, newly started Gateway timestamp, and Agent PID/start. Pin all of them. |
| Startup permission | `Run._execute,gateway_ready` | Exact complete stdout line `C8_OWNED_READY; coordinate the sole Backend command; request-stop only stops, never attests success` **and** matching `ready.json`. A snapshot alone or a copied stdout line cannot authorize dispatch. |
| Native snapshot | `G/observation.py:ready_snapshot`, `G/__main__.py:report`, `ops/mqtt/c8_observe.py:main` | Exactly 14 fields: mqtt_connected, ros_wait_graph_ready, mqtt_epoch, expected_command_ids, diagnostics, full_ready, minimal_ready, lifecycle, authority_valid, clock_consistent, instance, pid, start, observed_monotonic. Validate tuple, pinned instance/PID/start/epoch, running lifecycle, zero diagnostics, four readiness flags true, full/minimal false. |
| Freshness | `Run.gateway_ready`, `G/observation.py:ready_snapshot` | Native `ready --directory /tmp/c8-observation --ids c w s --instance INSTANCE` must return 0 and verify Pi-local process/age ≤7 seconds. Initial helper output must equal ready.json exactly; later samples may advance within the same Pi clock domain. No Mac/Pi monotonic subtraction. |
| Time budget | `Run._execute,wait_for` | Total observation deadline 60 seconds **including startup**, no reset after readiness. Agent startup shares one 10-second window; Gateway readiness gets another capped 10-second window. Backend anchors its own conservative deadline before invoking the launcher. |
| MQTT/ROS ownership | `G/mqtt_transport.py`, `G/ros_bridge.py`, `c8_agent_owner.py:launch,status,observe` | CONNACK plus both QoS-1 subscriptions, exactly Gateway + isolated WAIT Agent in loopback DDS domain 78, no /cmd_vel endpoints. Launcher retains Agent supervisor and matching pidfd observer before delivery. External exclusive credentials/DDS custody remain owner prerequisites. |
| One-shot stop | `Run._execute,cleanup` | Create private owned `request-stop` with exact bytes `STOP\n` once. Launcher performs original-container stop/wait, original Agent down, observer/supervisor reap and logs. Backend does not issue Docker stop or Agent down in parallel. |
| Cleanup results | `Run.cleanup,_execute`; `c8_agent_owner.py:launch` | `run.json` preserves primary_failure and cleanup_failures separately, always execution_success_verified=false. Require zero launcher exit, empty errors and exact identities. Actual Agent REAPED exit 0/bounded_out=false and matching observer exit are required by collect. |
| Durable ACKED | `ops/mqtt/c8_observe.py:main`, `G/observation.py:inspect_ack` | After verified Gateway stop: `acked --directory STATE --namespace NS --ids c w s`, existing state owner uid 10001. Read-only immutable SQLite/exclusive flock, no pending WAL; match ACKED/SUCCEEDED, namespace, command fingerprint, result hash and private ROS mapping. Refusal is NO_GO. |
| Collector | `ops/mqtt/c8_run.py:collect,main` | `collect --evidence-dir DIR --backend-command FILE --backend-result FILE --backend-ack FILE --journal-inspection FILE`. Takes **raw actual MQTT bodies**, no wrappers; filenames are caller supplied. Requires actual ROS result, ACKED inspection, original process/container exits and matching tuple/hashes. |
| Collector output | `collect` return | Exact event C8_ROBOT_EVIDENCE_CORRELATED, ids, robot_evidence_complete=true, backend_database_success_verified=false, c8_live_go=false. Backend canonical terminal GET is independent acceptance evidence. |

`ready.json` is written once, not periodically refreshed. Ongoing helper observations advance independently.
Backend additionally requires capture/start readiness age <2 seconds, duplicate report age <6 seconds,
>10 seconds remaining at start and >2 seconds remaining at actual command preparation/publication.
Both command expiry and the conservative total deadline apply. Lost readiness, process/custody loss,
changed tuple/epoch/instance, replay, helper timeout or ambiguous publication stops dispatch permanently.

The native 60-second window ends before `finally` cleanup. Backend separately bounds waiting for the
original launcher by 70 seconds (native explicit cleanup waits total at most approximately 67 seconds),
then actual payload transfer by 10 seconds. Manual post-run inspection/collection is outside both bounds. A timeout proves uncertainty, never exit or successful cleanup.

## Minimal Backend adapter and actual payload exports

All changes are operational harness code or offline tooling; the production application/JAR is unchanged. `C8BoundedLauncher` is the current `C8Session.RobotSide`
adapter. Older `C8ObservationCoordinator`, `C8CliObservations` and C7 are preserved for historical
regression; they must not be used as competing cleanup owners for this launcher.

`C8Backend` reuses C7 fixtures and production WorkflowRunService, outbox, inbox and persistence.
Fresh queued IDs are committed before becoming visible to the one-shot guard; only integer
CONDITION/WAIT duration_seconds=1 is admitted. `C8Session` applies the launcher deadline to readiness,
active publication and the existing 20-second result wait. A terminal committed success and complete
actual exports fence further publication before requesting stop. The authorized canonical query behind
GET `/api/workflow-runs/{runId}` must show the same SUCCEEDED run/task/step.

`C8PayloadExports` binds once to that committed handoff and writes immutable private 0600 files in the
new isolated Backend attempt directory, outside Git. These **Backend conventions**, also used in upstream
test fixtures, are not mandatory Robot filenames:

| Backend file | Actual source of body | Required ordering |
| --- | --- | --- |
| `command.json` | Actual production COMMAND passed to MqttWire.publish | Record only after the actual publish call returns; ambiguous calls produce no successful export and no retry. |
| `result.json` | Actual bytes accepted by production MqttInbound for STEP_RESULT | Parse/validate actual incoming body; record when its actual RESULT_ACK publish returns. Never construct successful result evidence. |
| `ack.json` | Actual production RESULT_ACK/ACCEPTED body | Production receive transaction has committed before publish; reject active transaction. Capture the callback's supplied wire because Paho passes raw `this`, bypassing the Spring publish proxy. |

Bodies are canonically serialized without changing fields or values. Exact duplicate deliveries never
rewrite artifacts; mismatches, missing/tampered files, partial exports or failed results cannot pass.
A returned Paho publish call proves local submission only; **durable Gateway ACKED requires the native
post-stop inspection and collector**, not these files alone. COMMAND_ACK/RECEIVED remains a required
production inbox receipt even though collect has no fourth Backend payload argument.

`Channel` still refuses by default. `C8SshChannel` supplies the real bounded SSH/process binding
using the existing hsmibot login and standard strict SSH host authentication. Dedicated UID-10001
SSH login, hardcoded host fingerprint and custom knownHosts input are removed for the academic MVP.
It still verifies 43 source hashes at Robot HEAD 2cb1026, 13 staged WAIT/helper/XML hashes and Pi UTC.
No readiness/result is synthesized; actual retained stdout/private native artifacts are captured.
After confirmed STOP/cleanup, only the three actual MQTT payloads are byte-verified on the Pi.
The adapter performs **no journal inspection or collection** and cannot emit final PASS. It records
c8-manual-evidence-pending.json with Backend terminal GET verified and Robot evidence unverified.
Existing locally authorized operator runs the unchanged ACKED inspector as the journal's existing
UID and runs collect as evidence owner. Existing local sudo may supply UID 10001; no account or
permission change is required by the adapter. The journal itself never moves. Final acceptance
requires real ACKED/collector and independent Backend terminal evidence for the same tuple.

`C8Runtime` is an executable on the existing harness classpath, not a unit-test simulation. It boots
the actual application with the scope guard installed before scheduling, Flyway disabled, Hibernate
validate and canonical DB/production MQTT settings. It uses the provisioned fixture and an operator's
real token through existing authenticated HTTP create/start/cancel/GET endpoints. It never mints
JWTs, provisions accounts/fixtures or skips AccountEligibility/HouseAccess. JDBC checks/locks preserve
historical C7 data; preflight refuses other active runs/commands. Existing production prepare/receive
transactions, wire calls and immutable receipts remain authoritative. No endpoint was added/changed.

Activation is disabled by default and requires --live-approved, an enabled private config, fresh
passing source/compiled-artifact fingerprint, an exact config/source-bound expiring owner approval,
canonical DB/history/clock/ownership, source/stage/standard SSH checks and actual broker/user authentication.
The publish ACL and external principal/image/DDS custody require explicit owner review, not inferred
permission from CONNACK or tests. A real accessible fresh WAIT fixture/token and owner-authorized local post-run journal inspection
are prerequisites; no such inputs were read/provisioned offline.

After one committed create, run writes c8-handoff.json and holds QUEUED for at most 45 seconds. The
separate launch CLI creates one session/tuple-bound <10-second operator release; only then does the
real retained Robot launcher begin its conservative 60-second window. This operator release never
substitutes for C8_OWNED_READY/ready.json/native helper readiness before authenticated start. Approval
changes/expiry fence actual publication and inbound work. Post-stop raw export transfer has a 10-second bound; the original run body is retained locally.
Canonical authenticated GET is checked again afterward. Manual inspection/collection follows outside
the observation window; pending is never final PASS and does not cancel an already successful run.
Exact config/approval shapes, commands and cancellation recovery are in [preflight](c8-preflight.md).

Normal and failure cleanup issue one STOP request and await that same launcher. They never launch a
second native cleanup owner. Failed STOP/exit/collection retains the first error and all cleanup
failures. A second call after uncertain STOP refuses to retry; after confirmed stop it is idempotent.
Backend cancellation is still attempted independently and fences its unique run; MQTT v1 has no
cancellation message and Agent WAIT does not acknowledge timer cancellation. Native ownership/exit
must therefore be proven separately. Backend death leaves the retained Robot launcher responsible for
its 60-second observation bound and cleanup; SIGKILL never proves the Backend run canceled.

### Complete Agent dependency and execution path

The former nine-file gap is resolved. [c8-agent-source-export.txt](c8-agent-source-export.txt) remains
the historical minimal runtime supplement allowlist; `export-list` prints that same list, not a claim
that these files are still missing from the combined exports. All nine files below are now verified:

| Supplementary module (under `A/`) | Actual role / dependency |
| --- | --- |
| `__init__.py` | Empty package initialization; no import side effects |
| `isolated_wait.py` | Strict JSON/admission and guarded WaitOnlyTestStep; imports models and steps.condition |
| `registry.py` | StepRegistry registers only the isolated CONDITION handler; imports steps.base |
| `request_pipeline.py` | ROS request/result, worker, duplicate/busy/cancel handling; imports dispatcher and models |
| `dispatcher.py` | Dispatches registered handler and converts exceptions to StepResult.failure; imports registry and models |
| `models.py` | StepRequest, StepResult, StepStatus, WorkflowContext; stdlib only |
| `steps/__init__.py` | Empty steps-package initialization |
| `steps/base.py` | Handler interface; imports models |
| `steps/condition.py` | Existing ConditionStep WAIT implementation; imports models and steps.base |

The original `A/wait_only_test_node.py:13–24` imports isolated_wait, registry and request_pipeline,
constructs StepRegistry and registers WaitOnlyTestStep. This closes **ten runtime modules**, including
both package initializers. AST traversal follows all internal edges and rejects missing/unreviewed
modules, dynamic exec/eval/import calls, relative imports or unreviewed external packages. Only stdlib,
`rclpy` and `std_msgs` are external runtime imports; no hardware/Nav2/adapter dependency is reachable.
Both supplementary upstream files are present and pinned:
`ros2_ws/src/robot_agent/test/test_isolated_wait_agent.py` and
`ros2_ws/src/robot_mqtt_gateway/test/helpers.py`. No additional runtime source export is required.

The actual request/result path is:

1. `G/protocol.py:74` and `G/engine.py:57` require the exact MQTT command tuple, CONDITION/WAIT and
   integer duration_seconds=1. Journal ownership/authority/epoch/deadline checks precede dispatch.
2. `G/journal.py:98` binds all three numeric IDs to private ROS workflow/step strings.
   `G/engine.py:139` publishes those strings with type/action/params. The Agent has no numeric commandId;
   it must not be expected to reconstruct one. Numeric stepRunId correlation belongs to the journal.
3. `A/isolated_wait.py:22,34` rejects duplicate JSON keys, nonfinite values, oversized UTF-8 requests,
   other actions and duration values whose exact type is not int or whose value is not 1 (including
   bool/float). `models.py:29` trims step/type/action strings; pipeline trims/defaults workflow_id.
   These general Agent conveniences do not relax the stricter MQTT wire boundary. Agent params may
   contain optional reason DELAY/USER_INSPECTION/CAMERA_STABILIZATION; none activates hardware.
   The Gateway sends only duration_seconds=1, selecting DELAY.
4. Pipeline admission precedes its single worker; `WaitOnlyTestStep.execute` checks admission again.
   `A/steps/condition.py:141` calls sleep(1) then returns actual StepResult SUCCEEDED, output
   `{action:WAIT,duration_seconds:1,reason:DELAY}`, error null. Dispatcher exceptions produce FAILED.
   `A/request_pipeline.py:303,387` publishes the original private IDs with that StepResult.
5. `G/engine.py:172` matches private IDs, validates the exact successful output and >=1 elapsed
   monotonic second, then emits MQTT STEP_RESULT with output `{duration_seconds:1}` and the original
   numeric tuple. FAILED preserves a bounded error. The existing Backend production inbox persists
   before publishing RESULT_ACK ACCEPTED; Gateway journal ACKED is committed before inbound PUBACK.

Agent busy/completed-step rejection is in-memory, with a FAILED duplicate response rather than durable
result replay. Gateway journal deduplication/cached result replay supplies persistence across MQTT
redelivery/restart. Do not redeliver directly to ROS. `A/request_pipeline.py:195,283` explicitly rejects
cancellation of CONDITION/WAIT: it does **not** cancel the active timer or imply exit. There is no MQTT
v1 cancellation message and no independent Agent step deadline. Backend cancellation fences its run;
Gateway expiry/epoch/restart fences late or uncertain results and never blindly executes intent again.
Agent destruction waits for the active worker (`shutdown(wait=True,cancel_futures=True)`); SIGTERM and
the launcher's 90-second hard bound are not substitutes for observed process exit.

## V38/V39 compatibility — source and historical evidence only

The previous documentation treated “V38 verified” as a possible V39 conflict. V38 success does not
imply V39 absence. The existing [C4.1 audit](flyway-v34-c41.md) explicitly records C41 public prepared
through V39 with matching checksums. `MigrationDiscoveryTest` independently checks unique V1–V39,
admin V34 checksum 2022882591, unchanged V35–V38 and byte-preserved moved V39 seed.
V38 is MQTT queue transport; V39 seeds nine DRAFT library versions and has no MQTT runtime dependency.
Its SHA256 is `42e31b9a75081038109efc142e0f383918e30ce97248180193788d8a7c573b26`.

This resolves the source/history interpretation, not current database state: no DB was connected.
Before an authorized live run, require the canonical C41 DB and reviewed current history/checksums.
Admin V34 + matching MQTT V35–V39 is supported; seed-as-V34, WSS/G4 V35/V36 or unknown history is NO_GO.
Do not repair, baseline, clone/reset sequences, reuse a different database namespace or auto-migrate.
Use a new isolated workflow/run scope in the canonical database and preserve every C7 row/artifact.

## Offline verification and exact coverage

Run `python3 -B scripts/c8.py offline` using the approved disposable environment in
[preflight](c8-preflight.md). Optional source arguments are --robot-source, --agent-supplement,
--observation-source and --launcher-source; corresponding C8_*_SOURCE variables select source only.
The first three archive siblings remain required. `check` verifies 50/43 files and ten Agent modules
then intentionally exits 2. `run/cancel` require the guarded explicit activation; `fenced` remains blocked. No environment-only bypass exists.
Maven uses -o, a sanitized environment, disabled .env imports and isolated H2 fixtures. No PostgreSQL,
HTTP listener or live transport test is selected.

Historical runtime-adapter results: **119 Java + 55 Backend Python + 11 Agent + 107 Gateway PASS**, zero failures/errors/skips.
Final results and exact exclusions are in [c8-upstream-verification.json](c8-upstream-verification.json).
Focused additions cover owned-ready signal/file identity, two startup windows and non-resetting global
deadline, host-clock separation, lost/stale snapshots, epochs, IDs, duplicate/ambiguous submission,
private/incomplete/tampered raw exports, actual Paho callback ACK capture after commit, one-shot STOP,
cleanup failure/timeout and explicit collector-host paths. Robot-side artifacts are simulated in
Backend unit tests; upstream collector tests correlate actual temporary synthetic SQLite fixtures.
Runtime additions also exercise injected process timeouts/standard SSH/clock, ambiguous launch/STOP,
actual-body transfer, approval scope/revocation, stale operator release and real authenticated
controller access/House denial via MockMvc. None is evidence of a real robot execution.

All **13 Paho transport tests** remain selected with paho-mqtt==2.1.0, alongside the **14 new bounded
launcher/collector/supervisor tests**. Dependency pins are jsonschema==4.19.2, PyYAML==6.0.2,
paho-mqtt==2.1.0. Only these and required dependencies were installed in an approved disposable
/private/tmp environment; versions/pip check were verified and the environment removed after testing.

Full Gateway discovery remains incomplete: six named Linux/pidfd/owner-path cases, five deployment
cases requiring six unexported templates, and unexported test_journal.py (unknown count) are not
claimed as passes or silently skipped. Three Agent normal/historical tests remain outside the
verified WAIT closure. `--require-gateway` therefore returns 2 after selected tests pass. The
selected upstream runner forbids live process/network/private-state operations.

## Remaining C8-LIVE GO/NO-GO and recovery

C8-LIVE is **NO_GO**. Before authorization: retain these reviewed source pins and passing regressions;
resolve or explicitly disposition incomplete Linux/deployment coverage with Robot owners; provision and review the
inputs for the real owned runtime binding: actual user authentication/isolated WAIT fixture, pinned
container IDs/trusted standard SSH access, owner approvals, local manual inspector authorization and private evidence custody.
Default blocked methods or saved JSON do not provide custody.
No Robot source change is demonstrated necessary for the five aligned interfaces.

Under separate controlled authorization, before dispatch: verify current TLS/ACL/broker readiness,
canonical V34–V39 DB lineage/checksums and isolated run namespace, exclusive principals/advisory lock,
clocks/authority/command expiry, exact ARM64 image/helper/XML staging, benign retained ROS container,
restart-disabled stopped Gateway, fresh private evidence/state scopes and absence of C7 Mock/extra DDS
participants/hardware endpoints. The owner enables only the genuine Backend tuple. Historical staging
and container status reports are not current readiness. No migration/reset is part of the attempt.

During the attempt only: require C8_OWNED_READY plus matching fresh ready.json/helper and all admission
checks before the sole Backend dispatch. Actual COMMAND/receipts/result/ACK, durable ACKED, Agent exit,
Gateway shutdown, collector success and independent canonical terminal GET are **acceptance evidence**,
never pre-run permission. Missing any evidence is unverified/NO_GO even if Backend reports success.

On failure: close publication, cancel/fence only the isolated Backend scope if still reachable, send
STOP once to the original launcher and await bounded cleanup. Preserve all artifacts and primary plus
cleanup errors. If Backend terminated, allow the retained Robot owner to reach its own deadline; do
not retry start/dispatch or create a second normal cleanup owner. Reconciliation after timeout or
SIGKILL requires separate owner approval with MQTT disabled and exact original identities. Preserve
journal/WAL/tombstones and previous C7 evidence; no state deletion, lock removal, fabricated ACK,
credential change or C7 replay is rollback. Leave external enabled=false and Gateway stopped only
after the authorized owner has verified original-owner shutdown; uncertainty remains NO_GO.

## Academic MVP simplification — 2026-10-27

Current verification: **121 Java + 55 Backend Python + 11 Agent PASS**, zero failures/errors/skips.
Gateway 107 is historical unchanged-source coverage, not rerun because exact pins are absent.
Details are recorded in c8-upstream-verification.json. Changes stay in the
operational harness/docs; production HTTP/MQTT and migrations/C7 are unchanged. Manual mode tests
prove no final PASS/cancellation of an already verified terminal run, and reject absent ACK payload,
cleanup failure and mismatched run identity. Standard host authentication/source/staged WAIT checks
remain. Local manual journal inspection is mandatory for PASS, not a dedicated SSH identity.

The shortest authenticated input is normal login by an existing verified USER owning an unused
isolated WAIT fixture. WorkflowDtos.StepWrite/WorkflowService.write do not set legacy param_in,
and no robot provisioning API exists; C7Fixtures' repository exception does not provide an
authenticated login. No public-API-only complete fixture provisioning is claimed. See the concise
[preflight](c8-preflight.md) for exact login capture/run/launch/manual inspection/collect/rollback.

## Staging fixture provisioning

A small JDBC-only C8StagingFixture executable, wrapped by scripts/c8_fixture.py, can provision
seven new isolated fixture rows after explicit approval. It verifies existing USER password/eligibility,
canonical DB/history and exclusive lock; it creates no account, JWT, runtime command or service.
Scope is repeatable only while unused and unchanged. Normal HTTP login with the supported mobile
transport and `/api/accounts/me` verification supplies the token; no direct JWT issuance.
Exact writes/commands/normal-login prerequisite: [fixture prep](c8-fixture-prep.md). No staging
connection/write or credential access was executed in this offline implementation.

Staging-preparation verification: **125 Java + 60 Backend Python + 11 Agent + 107 Gateway PASS**,
zero failures/errors/skips; full offline stamp refreshed/matched, liveApproved=false. Approved pinned
disposable environment recreated and removed. Operator confirmed no existing verified USER/password:
C8_FIXTURE_PREP_BLOCKED on normal registration/received-email OTP and authorized Backend/mail operation,
then seven approved fixture inserts. No artificially verified account or forged JWT is permitted.
