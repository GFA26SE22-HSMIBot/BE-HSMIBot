# C8 Backend ↔ verified Robot source handoff — 2026-10-26

**Offline contract integration implemented; C8-LIVE remains NO_GO.** No live launcher or observation
collector is enabled. `scripts/c8.py run`, `cancel` and `fenced` refuse execution before starting any
process or reading runtime settings. `check` verifies the source export, then exits 2 because it
cannot certify live readiness. No configuration, environment flag or Mock evidence bypasses this.

## Provenance and source-content review

Backend baseline: `10a14c5039fc262be7357c166ad9556faa6d2023`, branch
`feat/mqtt-robot-integration`. Authoritative Robot repository: `GFA26SE22-HSMIBot`, same branch,
operator-supplied commit `d4bb6548e174a83a2790923e0ade2aa4ae7aa1c3`.
Reviewed export: `/Users/thanhnh/MyComputer/CapstoneFa26/C8-robot-source-handoff/source`.
Archive SHA256 independently verified:
`591ebc58091d869612cface04e110b983b1543f24a8d76f4a176f7abe88e4834`.
All 27 regular files match their archive bytes; the ten directory entries are ordinary directories.
No symlinks, devices, unsafe archive paths, unexpected file types or oversized files were found.
Static review found no private-key blocks, JWT literals, credential-bearing URLs or nonempty
sensitive-named string assignments. Runtime-reading/startup code was inspected, never executed.

The association with the Git commit is supplied provenance; the archive contains no Git object database.
[The source lock](c8-robot-source-lock.json) records file hashes, not source, credentials or runtime data.
`c8_source.py` checks inventory, source/archive hashes, sensitive-content patterns and exact Backend/Robot
MQTT schema bytes without importing the export. The source tree remains outside Backend Git and unchanged.
No credentials, private config, certificates or journals were opened. `../HSMIBot` is not authoritative.

## Verified interface mapping

References below are relative to the exported Robot source root. `G/` abbreviates
`ros2_ws/src/robot_mqtt_gateway/robot_mqtt_gateway/`; `A/` abbreviates
`ros2_ws/src/robot_agent/robot_agent/`. References identify the actual functions and line locations
in the pinned export, not inferred interfaces.

| Interface | Verified source | Backend binding / rule |
| --- | --- | --- |
| Startup/selection | `G/__main__.py:80` | `--config` plus exactly one of `--check-config`, `--run-wait-only-staging`, `--run-c8-wait-only`; C8 requires non-null IDs before authority/runtime opens |
| Configuration | `G/config.py:32`, `ops/mqtt/gateway.c8.json.example` | Exact Config fields; disabled example; integral positive signed-64-bit `[commandId,workflowRunId,stepRunId]`; `gatewayConfig()` projects committed IDs and retains `enabled:false` |
| Authority | `G/config.py:84` | `enabled:true` and independently reviewed exact authority record; UTC `valid_until` >now and <=24h; no blanket auto-attestation |
| Gateway readiness report | `G/__main__.py:55` | Every 5 seconds: exactly `mqtt_connected`, `ros_wait_graph_ready`, `mqtt_epoch`, `expected_command_ids`, `diagnostics`, `full_ready:false`, `minimal_ready:false` |
| MQTT readiness meaning | `G/mqtt_transport.py:56`, `:78`, `:86` | Report's `mqtt_connected` actually reflects `transport.ready`: successful CONNACK plus two QoS-1 SUBACK grants; epoch changes on connect/disconnect; no C7 `SUBSCRIPTIONS_READY` event |
| ROS graph | `G/ros_bridge.py:15` | Exactly `/robot_agent_wait_only_test` and `/robot_mqtt_gateway`, one Agent request subscriber/result publisher and one Gateway request publisher; no `/cmd_vel` endpoints |
| Gateway ownership | `G/journal.py:16`, `ops/mqtt/compose.c8.yaml` | Persistent dedicated directory, same-directory flock, fixed container `hsmibot-c8-mqtt-gateway`; not a distributed lease |
| Agent ownership | `A/wait_only_test_node.py:40`, `ops/mqtt/c8_agent_owner.py:14` | Lock before ROS init; mode/uid checks; `/proc` PID/start-time/cmdline correlation; status prints `OWNED_WAIT_AGENT_RUNNING; READINESS_UNVERIFIED` |
| Agent launch | `ops/mqtt/c8-agent.sh:6`, `A/wait_only_test_node.py:79` | Explicit approval env, domain 78, CycloneDDS and fixed staged XML/source paths; sources only Humble setup; selects isolated entrypoint |
| Agent stop | `ops/mqtt/c8_agent_owner.py:31` | `down` revalidates owner, sends SIGTERM by pidfd; `status` exit 2 / `NO_VERIFIED_WAIT_AGENT_OWNER` after stop; never broad kill/pkill |
| Staging topology | `ops/mqtt/compose.c8.yaml`, `ops/mqtt/entrypoint.sh`, `ops/mqtt/cyclonedds.c8.xml` | Host network, loopback-only domain 78, uid 10001, read-only root/no devices/capabilities/Docker socket, restart disabled, persistent journal; entrypoint only Humble setup + Gateway module |
| Command admission | `G/engine.py:57`, `G/protocol.py:74` | QoS 1, retain false, authority and current epoch; exact MQTT schema; fresh new unexpired command and exact expected tuple before journal/ACK/ROS |
| ROS ID mapping | `G/journal.py:98` | `workflow_id=mqtt-v1:<sha256(namespace)[:16]>:<workflowRunId>`; `step_id=mqtt-v1:<commandId>:<random uuid hex>`; numeric stepRunId exists only in journal mapping |
| ROS request/result | `G/engine.py:139`, `:172` | Request: `workflow_id,step_id,type,action,params`; result: `workflow_id,step_id,status,output,error`; SUCCEEDED output exactly `{action:WAIT,duration_seconds:1,reason:DELAY}`, error null, >=1 monotonic second since dispatch |
| Native result log | `G/__main__.py:43` | `ROS_WAIT_RESULT_ACCEPTED` contains only event/workflow_id/step_id/status/output; it omits error, timestamp and numeric run/step tuple |
| Durable ACK | `G/engine.py:69`, `G/journal.py:149` | RESULT_ACK validates journal ownership and marks ACKED before inbound MQTT PUBACK; no native stdout ACK event exists |
| Uncertainty/recovery | `G/engine.py:16`, `:108`, `:150`, `:215` | Ambiguous receipt/intent is never rerun; failure before deadline, otherwise REVIEW; identical result backoff 0.5–5s, bounded to deadline+86400s, then UNCONFIRMED |
| Metadata preflight | `ops/mqtt/c8_preflight.py:48` | `--status` always returns 2 / live_ready=false; metadata can reject startup, cannot authorize it |

Authority's exact keys are `broker_host`, `broker_port`, `topic_prefix`, `robot_id`, `robot_username`,
`backend_username`, `single_backend_acl_verified`, `retained_messages_disabled`,
`canonical_database_preserved`, `dds_wait_only_isolation_verified`, `valid_until`.
The review file is external/private; it was not read and is never auto-generated as approved.

All four wire messages retain schemaVersion 1, robotId hsmibot and the same three integer IDs:
COMMAND CONDITION/WAIT input duration_seconds=1; COMMAND_ACK RECEIVED; STEP_RESULT SUCCEEDED output
`{"duration_seconds":1}`, error null; RESULT_ACK ACCEPTED. Failure is STEP_RESULT FAILED/output null/
nonblank error <=256 code points. Broker is TLS/MQTT5 at `hsmibot.tailefcec3.ts.net:8883`;
Robot Config uses prefix `hsmibot/v1`, whereas Backend settings use the full robot topic root.
The source schema and `docs/mqtt-v1.schema.json` are byte-identical.

## Discrepancies resolved from the earlier preparation

- The native report has no timestamp, Backend session ID, connection time, lease expiry or owner token.
  C7 Mock readiness and observer formats cannot be reused. Backend collection timestamps are internal
  observations only; putting `at`/`sessionId` into native JSON would invent a contract.
- The native report period is 5 seconds. The binding allows <6-second age while monitoring; it waits
  for a report younger than 2 seconds before start. It pins the MQTT epoch and fails on owner/epoch
  loss, nonzero diagnostics, stale/future data, wrong IDs, mode or types.
- Native ownership is local flock/PID identity plus graph checks and external exclusive credential/
  participant custody. It is not a remotely renewable distributed lease. Status text alone is insufficient.
- Source's acceptance windows are 60 seconds from Gateway startup and a 90-second Agent hard bound.
  Backend's internal Permit expires at the earlier bound; it is not a native lease. The existing
  Backend 30-second readiness/20-second result windows and 2-second safety margin remain conservative.
- ROS IDs are private strings, not numeric stepRunIds. A result log alone cannot prove all three IDs.
  The binding checks the actual journal mapping, command fingerprint/deadline, native result event and
  immutable MQTT result. ACKED journal state is required; PUBACK or a printed success is insufficient.
- The export includes the isolated Agent entrypoint but omits its import closure. Source-reported
  historical robot test counts are not rerun/certified by this Backend change.

## Minimum Backend implementation and limits

`C8NativeRobotSide` now implements the existing `C8Session.RobotSide` against these source-backed
fields. It rejects unknown fields/duplicate JSON/trailing JSON, checks tuple order and 64-bit integer
identity, derives the exact namespace/ROS mapping, verifies the canonical command fingerprint and
expiry, and requires both actual ROS result evidence and ACKED immutable journal result for success.
Its disabled config projection accepts only the reviewed Config field set and never enables dispatch.

`C8Backend` continues to use C7 fixtures and production WorkflowRunService/MqttOutbox/MqttInbound;
no transport, production endpoint, schema, migration or C7 behavior was changed. The H2 production
outbox/inbox test now uses the native binding with **simulated collection**, Backend-generated IDs,
commit-before-ACK assertions and duplicate delivery. The C8 guard scopes all work to the fresh run and
allows only one prepare/publication; failure/ambiguity closes the gate and cancels through the existing
state machine. C8Attempt retains private consumed scope/handoff/cleanup markers, and the PostgreSQL
ownership helper uses C7's advisory lock `70820261024`.

`Observations` and `Sample` are internal collector interfaces, not external evidence schemas. There
is no live implementation loading them from arbitrary JSON, no C7 Mock adapter and no CLI bypass.
A future collector must establish sole process/stream ownership and fresh observations before handing
native report/log/row data to this binding. It must not stamp old log lines with a fresh timestamp.
Current restrictions forbid opening live journals/config or starting that collector, and no available
native CLI exposes an application-ACK receipt on stdout. Therefore the launcher remains blocked.

The exact missing Agent files, under `A/`, are: `__init__.py`, `models.py`, `registry.py`,
`dispatcher.py`, `request_pipeline.py`, `isolated_wait.py`, `steps/__init__.py`, `steps/base.py`,
`steps/condition.py`. These are the pure staging closure explicitly named by the Robot runbook; direct
imports of registry/request_pipeline/isolated_wait in the entrypoint are unresolved in this export.
Local Python also lacks jsonschema/Paho/PyYAML; no packages were downloaded or protocol validator
substituted. Upstream Robot Engine/Agent suites were not run. No simulated result is live ROS evidence.

### Exact minimal supplementary source export

[c8-agent-source-export.txt](c8-agent-source-export.txt) is the machine-readable, repository-relative
allowlist of **exactly nine missing files**, derived from the pinned runbook's `git archive` command at
`ops/mqtt/C8-WAIT-GATEWAY.md:244`, minus the already-exported entrypoint. No directory globs, adapters,
credentials, runtime files or journals belong in this export. Export from commit
`d4bb6548e174a83a2790923e0ade2aa4ae7aa1c3`, keep it in a separate external supplement, and provide its
archive hash/provenance. Preserve the original 27-file export and its archive/hash unchanged.

`A/` means the full repository-relative prefix `ros2_ws/src/robot_agent/robot_agent/` below:

| Missing file | Verified reason for requesting it |
| --- | --- |
| `A/isolated_wait.py` | Entrypoint line 13 directly imports WaitOnlyTestStep, admission_error and decode_request; required before the actual handler/admission can be inspected or imported |
| `A/registry.py` | Entrypoint line 14 imports StepRegistry; lines 23–24 instantiate it and register the isolated handler |
| `A/request_pipeline.py` | Entrypoint line 15 imports AgentRequestPipeline; the node subclasses it and calls its request-pipeline initializer |
| `A/__init__.py` | Explicitly included in the authoritative staging command; export exact package initialization to inspect any import side effects, without assuming it is empty |
| `A/models.py` | Explicit staging-list member; its contents/import edges are unavailable, so its purported model dependencies are not yet certified |
| `A/dispatcher.py` | Explicit staging-list member; exported C8 test accesses `_dispatcher`, but the actual module import graph still requires this source |
| `A/steps/__init__.py` | Explicit staging-list member; inspect exact steps-package initialization rather than assuming namespace/empty-package behavior |
| `A/steps/base.py` | Explicit staging-list member; no readable source currently establishes its import edges or implementation |
| `A/steps/condition.py` | Explicit staging-list member, also identified as the existing WAIT handler by the runbook's source assessment; inspect its implementation/dependencies before claiming the pipeline works |

Only the first three are currently proven **direct imports**. The nine-file set is the minimal
supplement reproducing the verified runbook's declared staging set, not a claim that the complete
transitive Python import closure has already been inspected. The six missing modules' internal
dependencies cannot be inferred from their names. Inspect these files after export and request another
production source file only if a concrete import requires it. No additional production dependency is
demonstrated by the source currently available. rclpy/std_msgs and Python dependencies are environment
prerequisites, not extra Robot source-export paths.

If choosing to rerun the **existing upstream** `robot_mqtt_gateway/test/test_c8.py`, two additional
test-only files are demonstrably needed: `ros2_ws/src/robot_mqtt_gateway/test/helpers.py` (imported at
line 15) and `ros2_ws/src/robot_agent/test/test_isolated_wait_agent.py` (loaded at lines 85/98).
They are not part of the minimal runtime nine-file manifest or required for the current Backend
regressions. Their own transitive test dependencies remain unknown until those files are inspected.

### Supported observation/recovery coordination

`C8CliObservations` is a concrete in-process observation buffer for the existing native binding.
It accepts only native report/result JSON from an independently verified owned capture channel.
Capture sequence and capture time are internal metadata, not invented Robot fields. Identical replay
of a capture is idempotent and never refreshes report age; sequence reuse with a changed time/body,
out-of-order frames, wrong tuple/private IDs, epoch changes and conflicting ROS events latch review.
A new owned report at the source's five-second cadence may refresh readiness. Storage is bounded to
the latest report/capture and one immutable result event. Old `docker logs --tail` data cannot simply
be assigned fresh metadata; owned/fresh collection remains an authorization and verification boundary.

Existing mechanisms require **no Robot runtime code changes** to expose these limited observations:

| Existing interface | What it exposes | What it cannot prove |
| --- | --- | --- |
| Gateway compose logs | Native five-second report and ROS_WAIT_RESULT_ACCEPTED event | Freshness/sole stream identity from a tail snapshot, durable RESULT_ACK, full numeric tuple in ROS event |
| Agent owner `status` | Helper validated a PID/start-time/cmdline record when status is 0 | ROS readiness, exclusive host custody or completion of a particular WAIT |
| `c8_preflight.py --status`, Docker metadata commands in the runbook | Container/network/health rejection information | Live authorization or positive readiness; preflight always returns 2 |
| Gateway compose `stop -t 15` | Stop request command completion | Independently observed container identity/stopped state |
| Agent owner `down` | Verified-pidfd SIGTERM was requested when exact success output is returned | Agent has exited or drained its worker |
| Agent owner status exit 2 | No owner can be verified | Absence of an Agent: unsafe/stale records, permissions and other errors share this result |

The CLI-only observer deliberately returns no journal row and cannot certify `resultAckPersisted`,
even after a native SUCCEEDED log. There is no supported stdout/CLI application-ACK receipt to parse.
It neither reads the journal nor invents an ACK event or journal command.

Its cleanup request coordinator uses only the exact three commands already in the Robot runbook:
Gateway stop, Agent down, Agent status. It supplies runner time budgets of 20/10/10 seconds; a future
authorized runner must enforce them. Default execution is blocked. An uncertain Gateway stop skips
Agent signaling; cleanup still records status if ownership was verified. Requests are one-shot;
calling cleanup again does not rerun them. All outcomes remain `C8_NATIVE_CLEANUP_UNCONFIRMED` because
these CLI replies alone do not establish native exit. `C8Session` attempts Backend fencing independently
and preserves the original error plus both cleanup errors using suppressed exceptions.

This source-supported parsing/request ordering does not depend on the missing Agent modules.
**The dependency boundary is actual Agent pipeline import/execution and complete native success/exit
proof.** Work stops there: no assumed transitive imports, live runner, journal access, process signals,
new native evidence format or recovery guarantee is enabled.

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

## Offline Mac commands — executable now

```sh
python3 -B scripts/c8.py offline --robot-source /Users/thanhnh/MyComputer/CapstoneFa26/C8-robot-source-handoff/source
python3 -B scripts/c8.py export-list --robot-source /Users/thanhnh/MyComputer/CapstoneFa26/C8-robot-source-handoff/source
python3 -B scripts/c8.py check --robot-source /Users/thanhnh/MyComputer/CapstoneFa26/C8-robot-source-handoff/source
git diff --check
```

`offline` reviews the pinned export and runs selected in-process Python/Java/H2 regressions. Maven
uses `-o`, environment allowlisting and disabled .env imports. No sockets, web listeners, PostgreSQL,
Docker, SSH, ROS, Gateway or MQTT process is selected. `check` verifies all 27 files then intentionally
returns 2 / NO_GO. `run/cancel/fenced` also return 2 without launching anything. Do not invoke
`scripts/c7.py offline`; its PostgreSQL/live-environment checks are outside this task.

Previous selected verification: **69 Java + 35 Python passed, 0 failures/errors/skips**, including the
native binding, production commit-before-ACK/duplicate path, cancellation/reconnect/timeout cases,
source integrity and V1–V39 discovery/hash checks. `git diff --check` passed. All 27 exported files still
match the pinned archive. Actual Robot Engine/Agent and live E2E suites were not executed.

C8-FINAL-OFFLINE-INTEGRATION verification: **80 Java + 38 Python passed, 0 failures/errors/skips**.
The added coverage includes initial disconnected epoch 0, capture replay/retimestamping, tuple/epoch
failure, immutable duplicate/conflicting ROS events, readiness timeout and Backend cancellation,
cleanup ordering/budgets/no blind retries, blocked default execution and retention of original plus
Backend/native cleanup failures. Manifest derivation and the two conditional test-only dependencies
are checked against the pinned source. `git diff --check` passed; all 27 exported files remain unchanged.

## Future Pi commands — verified syntax, NOT authorized/executed here

Use the authoritative Pi repository, not the Mac export. These commands come from
`ops/mqtt/C8-WAIT-GATEWAY.md`, `compose.c8.yaml`, `c8-agent.sh` and `c8_agent_owner.py`.
First independently verify benign retained ROS PID1, dependencies, exact staged source closure/XML,
persistent C8 journal, mounts, DNS/TLS/ACL, clocks and sole principals. The operator-reported existing
staging config remains disabled with null IDs. Do not repeat first-time initialization or overwrite it.
Only a separately authorized live task may bind the newly committed tuple and enable it.
No credentials, authority flags, certificate contents or runtime settings are generated here.

Metadata/check interfaces (even these were not executed during this task):

```sh
cd /home/hsmibot/GFA26SE22-HSMIBot
python3 -B ops/mqtt/c8_preflight.py --status
PYTHONPATH=ros2_ws/src/robot_mqtt_gateway python3 -B -m robot_mqtt_gateway --config "$HSMIBOT_C8_CONFIG_FILE" --check-config
docker compose -p hsmibot-c8 -f ops/mqtt/compose.c8.yaml --profile c8-wait config --quiet
```

After the Robot runbook's exact pure-source staging into the retained, verified benign ROS container,
the approved Agent and Gateway launch interfaces are:

```sh
docker exec -u ubuntu -e HSMIBOT_C8_LIVE_APPROVED=YES -e ROS_DOMAIN_ID=78 -e ROS_LOCALHOST_ONLY=0 -e RMW_IMPLEMENTATION=rmw_cyclonedds_cpp -e CYCLONEDDS_URI=file:///tmp/hsmibot-c8-cyclonedds.xml gfa26se22-hsmibot-ros timeout --signal=TERM --kill-after=5s 90s bash /tmp/hsmibot-c8-agent.sh
docker compose -p hsmibot-c8 -f ops/mqtt/compose.c8.yaml --profile c8-wait up --no-deps -d robot-mqtt-gateway
docker compose -p hsmibot-c8 -f ops/mqtt/compose.c8.yaml --profile c8-wait logs --tail 30 robot-mqtt-gateway
docker exec -u ubuntu gfa26se22-hsmibot-ros python3 -B /tmp/hsmibot-c8-agent-owner.py status
```

The Agent runs in a dedicated terminal; the Gateway starts in another. Container image build,
container start and source staging have separate prerequisites in the Robot runbook; the commands
above do not authorize them. A `logs --tail` snapshot is an operator diagnostic, not fresh/session-bound
readiness. The Backend must first create/export committed IDs, then coordinate native startup, then
start its workflow only after native readiness. There is still no executable Mac live command:
`python3 -B scripts/c8.py run` deliberately fails until a verified owned collector/recovery path exists.
Do not copy C7 SSH/Mock commands or publish COMMAND from a terminal to bridge this gap.

## Evidence, shutdown and recovery

Acceptance requires the exact committed COMMAND; durable native COMMAND_ACK RECEIVED; actual Agent
private-ID receipt/result and >=1 monotonic second; the Gateway's native ROS_WAIT_RESULT_ACCEPTED event;
its exact command/fingerprint/deadline/private-ID/result mapping; Backend durable StepRun/TaskRun/
WorkflowRun SUCCEEDED, one immutable receipt/result and command ACKED/attempts=1; RESULT_ACK ACCEPTED;
and native journal ACKED. Collection must be owned/fresh and restricted to the new C8 scope.
No native stdout field supplies ACKED, a source timestamp or numeric stepRunId in the ROS event.
Do not synthesize these fields or read/transfer actual journals under this task's authorization.

Close the Backend publication gate first. On failure/timeout/owner loss, cancel and fence the unique
Backend scope independently of native cleanup; an ambiguous command is never blindly retried. Then
stop Gateway ingress, stop only the verified Agent owner, and confirm cleanup using the actual interfaces:

```sh
docker compose -p hsmibot-c8 -f ops/mqtt/compose.c8.yaml --profile c8-wait stop -t 15 robot-mqtt-gateway
docker exec -u ubuntu gfa26se22-hsmibot-ros python3 -B /tmp/hsmibot-c8-agent-owner.py down
docker exec -u ubuntu gfa26se22-hsmibot-ros python3 -B /tmp/hsmibot-c8-agent-owner.py status
```

After shutdown the runbook expects `NO_VERIFIED_WAIT_AGENT_OWNER` / exit 2, but this is **not sufficient
exit proof**: `c8_agent_owner.py` uses the same output for unsafe/stale records and inspection failures.
Require independently owned exit/stopped-state verification before marking native cleanup complete.
Without it retain CLEANUP_REQUIRED/NO_GO. Close Backend MQTT/application before
releasing its canonical DB lock. Stop the retained ROS container only if this C8 session started it
and no other owner adopted it; broker operations remain separately owned/authorized. Leave Gateway
stopped/restart disabled and restore external enabled=false under live authorization. Preserve C8
journal/WAL/tombstones and all C7 artifacts. Never use compose down, volume deletion, pkill, credential
changes, journal deletion or auto-resume of C7 as rollback.

SIGKILL cannot run cleanup. Recovery must be MQTT-disabled, resolve ambiguous create/start by recorded
unique fixture scope, cancel only its nonterminal work, verify no scoped QUEUED/DELIVERED command and
reconcile native state. Failed cleanup remains CLEANUP_REQUIRED; BACKEND_FENCED alone does not certify
native cleanup. Do not re-enable/retry the old command. A new attempt requires new Backend IDs, a fresh
private directory and all gates again. Native uncertain restart becomes FAILED or REVIEW, never rerun.

## Remaining GO/NO-GO gates

- Obtain/review the nine missing pure Agent files and use reviewed offline dependencies to exercise
  the actual Agent/Gateway pipeline. Current tests establish Backend and native-shape compatibility.
- Authorize and verify an owned, bounded live capture/runner and launcher. The offline observation
  buffer, duplicate/epoch fencing and cleanup-request ordering are implemented; actual collection,
  singleton/exit proof and ACKED journal observation remain blocked. No native remote application-ACK
  or unambiguous exit receipt exists in this export; identify a separately reviewed observation path
  rather than guessing a CLI or treating failed owner verification as success.
- Separately authorize live operations; verify current broker/ACL/TLS/DNS, principal custody, canonical
  DB/history, clocks, loopback DDS/graph containment, benign ROS PID1 and current robot/process ownership.
  Reported prior ARM64/dependency success is historical, not current session readiness.
- Use only new committed Backend IDs, explicit enabled/tuple staging, dedicated persistent C8 state,
  a single CONDITION/WAIT integer duration_seconds=1, no Mock or hardware-capable action path.

No runtime readiness gate has been certified by this source review or offline test run.
