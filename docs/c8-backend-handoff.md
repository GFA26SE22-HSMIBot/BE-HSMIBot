# C8 Backend ↔ verified Robot source handoff — 2026-10-26

**Offline contract integration implemented; C8-LIVE remains NO_GO.** No live launcher or observation
collector is enabled. `scripts/c8.py run`, `cancel` and `fenced` refuse execution before starting any
process or reading runtime settings. `check` verifies the source export, then exits 2 because it
cannot certify live readiness. No configuration, environment flag or Mock evidence bypasses this.

## Provenance and source-content review

Backend baseline for this verification: `32cca12b09d7c8ca971bdaa344249352cfb45a91`, branch
`feat/mqtt-robot-integration`. Authoritative Robot repository: `GFA26SE22-HSMIBot`, same branch,
operator-supplied commit `d4bb6548e174a83a2790923e0ade2aa4ae7aa1c3`.
Reviewed export: `/Users/thanhnh/MyComputer/CapstoneFa26/C8-robot-source-handoff/source`.
Archive SHA256 independently verified:
`591ebc58091d869612cface04e110b983b1543f24a8d76f4a176f7abe88e4834`.
All 27 regular files match their archive bytes; the ten directory entries are ordinary directories.
No symlinks, devices, unsafe archive paths, unexpected file types or oversized files were found.
Supplement: `/Users/thanhnh/MyComputer/CapstoneFa26/C8-robot-source-handoff/agent-supplement-source`.
Its archive SHA256 independently matches
`8fcb234177520c6c7aa01b9c743363c8a92a0b52751dca5e7125450509aff5de`.
All eleven supplementary regular files match their archive bytes and the exact requested nine runtime
modules plus two upstream test files. Both exports passed inventory, path/type/size checks and static
review for private-key blocks, JWT literals, credential-bearing URLs and nonempty sensitive-named
string assignments. No matches were found. Runtime-reading/startup code was inspected, never executed.

The association with the Git commit is supplied provenance; the archive contains no Git object database.
[The original lock](c8-robot-source-lock.json) and [supplement lock](c8-agent-supplement-lock.json)
record file hashes, not source, credentials or runtime data. `c8_source.py verify_pair()` checks both
inventories, source/archive hashes, sensitive-content patterns, the complete Agent import graph and
exact Backend/Robot MQTT schema bytes without importing the exports. Both source trees remain outside
Backend Git and unchanged. The separate upstream test runner executes reviewed temporary copies under
the supplied fake ROS/executor, with process/network/device/private-state access blocked.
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
| Agent stop | `ops/mqtt/c8_agent_owner.py:31` | `down` revalidates owner and requests SIGTERM by pidfd; it does not wait for exit. Status exit 2 / `NO_VERIFIED_WAIT_AGENT_OWNER` also covers verification errors; never broad kill/pkill |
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
- The supplementary export now closes the complete isolated Agent runtime import graph. Selected
  upstream Agent tests were rerun offline; historical Robot/Gateway test counts are not certified here.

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

The Agent import/execution dependency is resolved offline. The remaining boundary is complete native
success/exit proof and an authorized owned collector. No live runner, journal access, process signal,
new native evidence format or recovery guarantee is enabled by this verification.

### Minimal separate Robot observation task, if stdout/status-only collection is required

No change to Agent execution, MQTT messages, Gateway dispatch/deduplication or database migrations is
required by the verified WAIT pipeline. Existing persisted journal state and Linux/Docker process
identity could support an external collector **after separate authorization** for bounded read-only
observations. That would require collector implementation and verification, not new Robot execution
semantics. No journal/OS/Docker observations were performed here.

Under the current no-journal/stdout-status-only boundary, the existing interfaces cannot supply all
acceptance/cleanup evidence. The following is a **proposed separate Robot Codex task**, not an existing
CLI, field schema or implementation. Keep C8-LIVE blocked until its implementation/source is reviewed:

| Exact Robot source file | Smallest observation change if using this path |
| --- | --- |
| `ros2_ws/src/robot_mqtt_gateway/robot_mqtt_gateway/__main__.py` | Extend the owned C8 report using existing `journal.get(config.expected_command_ids[0])`. Expose only the admitted command's committed state, exact tuple/fingerprint/deadline/private-ID/immutable result mapping, with process-instance/capture identity and time. Report ACKED only after the actual commit. No arbitrary journal dump, credentials, invented ACK from PUBACK, second Gateway or ROS participant. Preserve existing readiness keys/semantics; version/test any additional observation envelope before Backend accepts it. |
| `ops/mqtt/c8_agent_owner.py` | Retain verified PID/start-time identity and pidfd-only signaling. Bound the wait for that exact process's exit; distinguish proven exit from unsafe/stale records, permission failures, PID reuse, timeout or unavailable pidfd. Do not equate status exit 2 or TERM request with completed shutdown; uncertain outcomes stay NO_GO. |
| `ops/mqtt/c8_preflight.py` (only if Robot hosts metadata collection) | Extend the existing allowlisted Docker metadata observation to bind immutable container ID/start identity and running/stopped state, so cleanup can verify the same owned Gateway stopped. Exclude Config.Env/private mounts and preserve live_ready=false. An authorized external collector may supply this observation instead, so this file change is conditional. |

Add focused offline tests in `ros2_ws/src/robot_mqtt_gateway/test/test_c8.py` for committed ACK versus
PUBACK, exact scope/mapping, stale process/capture/epoch, PID reuse, exit wait timeout/error and
container replacement. Do not change `wait_only_test_node.py`, `request_pipeline.py`, `condition.py`,
MQTT schema or engine recovery rules to manufacture proof. Return a non-sensitive source-only export
and test results. Backend then needs an owned bounded collector wired to its existing binding, with
source freshness, session identity and cleanup verified; no new format is accepted automatically.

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

`offline` reviews both pinned exports and runs selected in-process Python/Java/H2 regressions plus
upstream Agent tests. Use `--agent-supplement /Users/thanhnh/MyComputer/CapstoneFa26/C8-robot-source-handoff/agent-supplement-source`
if overriding its default sibling location (or C8_AGENT_SUPPLEMENT). Maven uses `-o`, environment
allowlisting and disabled .env imports. No sockets, web listeners, PostgreSQL, Docker, SSH, ROS, Gateway
or MQTT process is selected. `check` verifies all 38 files / 10 Agent modules then intentionally
returns 2 / NO_GO. `run/cancel/fenced` also return 2 without launching anything. Do not invoke
`scripts/c7.py offline`; its PostgreSQL/live-environment checks are outside this task.

Current selected verification (2026-10-26): **80 Java + 42 Backend Python + 11 upstream Agent Python
passed; 0 failures/errors/skips within these selections**. The previous 80 Java + 38 Python result is
historical. Java covers C8 session/backend/attempt/native binding/CLI observation, C7 regressions,
MQTT contracts/production persistence and V1–V39 discovery. New Python tests pin the complete graph,
reject changed supplementary bytes before import, check upstream selection and guard runtime I/O.

`c8_upstream.py` stages only the 38 hash-verified source files in an ephemeral external directory;
no Robot source enters Backend Git. Eleven unchanged upstream Agent tests run actual admission,
registry/dispatcher/ConditionStep/StepResult/pipeline code with the upstream fake ROS, manual executor
and injected sleep. They cover WAIT success/IDs, rejected hardware/actions/durations/JSON, duplicates,
busy state, cancellation rejection and handler failure. This is actual handler code under test fakes,
not live ROS evidence or a replacement evidence adapter. Temporary copies are removed afterward.

Three Agent tests are explicitly **not selected**, not counted as passes or skips:

- `test_every_gateway_allowlisted_operation_except_wait_is_rejected` requires absent historical
  `ros2_ws/src/robot_gateway/robot_gateway/realtime_protocol.py`.
- `test_normal_default_still_constructs_original_adapters_and_dispatch_rules` requires absent normal
  `ros2_ws/src/robot_agent/robot_agent/agent_node.py`, outside the WAIT-only closure.
- `test_standard_main_and_test_selection_are_distinct_without_real_ros` requires normal agent_node,
  `ros2_ws/src/robot_agent/setup.py` and the Linux ownership entrypoint.

Gateway upstream Engine/C8 suites were **not run**: local jsonschema/PyYAML/Paho are unavailable
(`jsonschema`, `yaml`, `paho` imports). `G/protocol.py` needs jsonschema (setup pin 4.19.2), test_c8.py
needs PyYAML (runbook 6.0.2), and transport needs Paho (setup pin 2.1.0). Local rclpy/std_msgs are also
absent; the selected Agent tests intentionally supply their reviewed fakes. No dependency was installed,
validator substituted or Robot service started. The full combined Gateway → actual Agent → ACKED
upstream lifecycle therefore remains an offline verification gap, not a newly missing WAIT module.
Rerun that existing suite with reviewed offline dependencies when available; do not export normal
hardware modules just to increase this test count. Both exports still match their archives.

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

- Supply reviewed offline Gateway test dependencies and pass the existing combined Gateway/actual
  WAIT Agent lifecycle, correlation, epoch/restart and durable ACK tests. The complete Agent runtime
  import closure and its selected actual handler tests are verified; no more WAIT source is missing.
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
