# C8 Backend ↔ Robot observation handoff — 2026-10-26

**Offline coordination implemented; C8-LIVE remains NO_GO.** Backend baseline:
`1218e08478869f16724f13cb1a5d57ff260d0272`, branch `feat/mqtt-robot-integration`.
No SSH, Docker, ROS, Broker, Gateway, Agent or Backend live process was started; no MQTT command,
credential/private config/journal access, staging DB write or migration was performed. Production
MQTT, migrations and C7 source/evidence are unchanged. Robot exports remain read-only outside Git.

## Source provenance, review and precedence

Authoritative Robot repository is `GFA26SE22-HSMIBot`, branch `feat/mqtt-robot-integration`.
`../HSMIBot` is not authoritative. Source locations are under
`/Users/thanhnh/MyComputer/CapstoneFa26/C8-robot-source-handoff/`:

| Export | Commit | Files | Independently checked archive SHA256 |
| --- | --- | --- | --- |
| `source` | `d4bb6548e174a83a2790923e0ade2aa4ae7aa1c3` | 27 | `591ebc58091d869612cface04e110b983b1543f24a8d76f4a176f7abe88e4834` |
| `agent-supplement-source` | same Agent base | 11 | `8fcb234177520c6c7aa01b9c743363c8a92a0b52751dca5e7125450509aff5de` |
| `observation-source` | `3785029b1d63d8b1bbbddebf7e98803b89bdae22` | 8 | `4803f74764475e4641eb9a45f74a2659c5f5a17595ae4bcda85e8b3d7b19df7c` |

The concise executable [preflight plan](c8-preflight.md) separates pre-command GO requirements from
result/ACKED/exit evidence collected only during or after the attempt.

All 46 supplied file entries match their archive bytes and pinned inventories. New observation source
supersedes exactly five older paths: `ops/mqtt/C8-WAIT-GATEWAY.md`, `ops/mqtt/compose.c8.yaml`,
`ops/mqtt/c8_agent_owner.py`, Gateway `__main__.py` and Gateway `test/test_c8.py`. The merged source has
**41 effective files**. No symlinks, unsafe archive members, unexpected file types, oversized files,
private-key blocks, JWT literals, credential URLs or nonempty sensitive-named string assignments were
found. The three source locks record only paths/hashes/provenance; no Robot source is copied into Git.
Association with Git commits is supplied provenance; these archives do not contain Git objects.

`scripts/c8_source.py verify_all()` verifies all archives/exports and overlay precedence before tests.
The upstream runner stages the merged reviewed files plus the actual Backend MQTT schema reference
in an ephemeral external directory, uses `-B` and removes that directory. The reference occupies the
upstream test's expected docs/contracts path; its bytes are already checked against the pinned Robot
packaged schema. No missing Robot deployment template is synthesized. Exports are neither imported in place nor modified. Process/network/
device/private-state access is blocked in the upstream runner. No dependency was installed.

## Verified observation mapping

References are relative to the Robot repository. `G/` means
`ros2_ws/src/robot_mqtt_gateway/robot_mqtt_gateway/`; `A/` means
`ros2_ws/src/robot_agent/robot_agent/`. Use the newest export for superseded files.

| Interface | Verified source | Backend rule |
| --- | --- | --- |
| Snapshot startup/report | `G/__main__.py:13,58,99`, new `compose.c8.yaml` | `--observation-dir /tmp/c8-observation`; fresh exclusive private directory. Five-second reports include running lifecycle, authority and clock flags. Starting/stopping snapshots cannot authorize dispatch. |
| Local readiness inspection | `G/observation.py:55`, `ops/mqtt/c8_observe.py:13` | `ready --directory ... --ids command workflow step [--instance ...]`; exit 0 only after local process/pidfd/cmdline, exact IDs, lifecycle/authority/MQTT/ROS and monotonic age 0–7 seconds pass. Recheck using pinned instance. |
| Snapshot shape | `G/observation.py:34`, `G/__main__.py:58` | Exactly the seven original report fields plus `lifecycle`, `authority_valid`, `clock_consistent`, `instance`, `pid`, `start`, `observed_monotonic`. Source monotonic time is local to Pi; never compare it to Mac time or label it a UTC timestamp. |
| MQTT/ROS readiness | base `G/mqtt_transport.py`, `G/ros_bridge.py` | MQTT ready means CONNACK plus both QoS-1 SUBACK grants. Exact two-node WAIT graph, domain 78 loopback, no cmd_vel endpoints. Snapshot is evidence, not execution authority. |
| Agent observation | new `ops/mqtt/c8_agent_owner.py:52,78,110` | `observe --timeout 95` starts before delivery, validates held lock/PID/start/cmdline/non-zombie identity, retains pidfd and emits OWNED_WAIT_AGENT_OBSERVED with `readiness_verified:false`. Keep that observer through cleanup. |
| Agent termination | same file | `down --pid ORIGINAL_PID --start ORIGINAL_START --timeout 10`; exact original identity, pidfd signal/wait. OWNED_WAIT_AGENT_EXIT_CONFIRMED has same PID/start and `exit_code:null`. Separate foreground launch status must be 0; 124/137 fails acceptance. |
| Legacy owner status | same file | `status` text remains READINESS_UNVERIFIED. Exit 2 / NO_VERIFIED_WAIT_AGENT_OWNER remains ambiguous. Neither is process-exit proof. |
| Gateway exit | `G/observation.py:141`, updated runbook cleanup | Stop/wait original full container ID, then allowlisted Docker metadata with matching ID/start/name, exited/running=false/PID=0/exit=0/restarts=0/no OOM/error. Stop request exit alone is insufficient. |
| Durable ACK inspection | `G/observation.py:89`, `ops/mqtt/c8_observe.py:13` | `acked --directory STATE --namespace NAMESPACE --ids command workflow step` only after Gateway stop. Existing owner uid 10001, no Journal writer construction. Nonblocking exclusive flock, mode=ro&immutable=1, namespace/scope/fingerprint/result validation; pending WAL refuses inspection. |
| ACK summary | same function | C8_JOURNAL_INSPECTED with exact IDs, namespace/state/acked/result_status/result_sha256/command_fingerprint/ros_workflow/ros_step and `live_execution_verified:false`. CLI exit 0 additionally requires ACKED and SUCCEEDED. No raw ACK packet or result envelope is returned. |
| Real result evidence | new `G/__main__.py` on_result; unchanged Engine/Journal | Existing subscriber emits ROS_WAIT_RESULT_ACCEPTED with private IDs/status/output. Actual Engine validates result and >=1 monotonic second. Journal maps numeric tuple to private ROS IDs and commits ACKED before inbound PUBACK. |

The observed/exit Agent events have exactly `{event,pid,start,readiness_verified}` and
`{event,pid,start,exit_code}` respectively. Snapshot instance/PID/start and both container IDs must stay
pinned. Readiness stderr/errors, stale/replayed/changed snapshots, epoch changes, observer loss or
ownership conflicts never authorize start/resume. full_ready and minimal_ready remain false.

## Minimum Backend implementation

`C8ObservationCoordinator` is the new test-scope RobotSide binding to these contracts. It reuses
`C8NativeRobotSide` for existing readiness/permit windows, strict JSON/64-bit tuple checks and result
canonicalization. Projection of verified snapshot fields into the old seven-field readiness check is
internal only; it is never passed off as native stdout. The actual observer event establishes Agent
ownership; no legacy status string is fabricated. The older `C8CliObservations` is retained only for
historical/base-contract regression tests; its unqualified `down` request must not be used with 3785029.

The new binding constructs exact argv arrays for ready, exact-ID stop/wait/metadata, identity-bound
down and post-stop acked. Its Port must provide original launch/container custody, the owned live
observer/result streams and bounded command execution. **All default Port methods throw
C8_LIVE_OPERATIONS_BLOCKED. There is no enabled process/SSH runner or arbitrary evidence-file loader.**
Custody/observer callbacks are required trust boundaries for a future authorized collector, not proof
established by injecting JSON or setting an environment variable.

Coordination is now:

1. Verify source contract before fixture creation. Existing `C8Backend` uses C7Fixtures and production
   WorkflowRunService/outbox/inbox to commit fresh run/step/command IDs. No terminal MQTT publication.
2. Bind original container/launch identities and Agent observer, then inspect owned readiness for that
   exact tuple. Pin snapshot instance/PID/start and epoch. Only integer one-second CONDITION/WAIT is
   admitted. The 30-second readiness, Gateway 60-second and Agent 90-second acceptance bounds remain.
3. Dispatch once via production outbox. Never repeat prepare/publication after ambiguity. Monitor
   native readiness and Backend guard. Repeated identical observed_monotonic snapshots retain their
   first Backend collection time; they cannot refresh the six-second local age bound. Start still
   needs a response collected within two seconds; this does not claim native source age <2 seconds:
   Pi's helper independently enforces its <=7-second monotonic source-age contract.
4. After production Backend completion, close the command publication gate. Wait for the owned
   correlated ROS result if still absent, within the existing result deadline. Stop Gateway ingress,
   wait and validate exact-container metadata; stop only the original Agent, retain its observer exit
   and foreground launch status. Attempt independent cleanup steps even after failures.
5. Once cleanup is proven, invoke the post-stop ACK inspector once. Match exact IDs/namespace,
   command fingerprint, private ROS mapping and canonical expected MQTT-result SHA256 with the
   committed handoff and actual correlated ROS event. Do not invent a journal row, packet capture,
   persisted ACK from PUBACK or `live_execution_verified:true`.
6. Declare coordinator success only after all evidence passes and the original result/permit/expiry
   bounds still hold. A post-stop operation cannot extend the 20-second result deadline. Closing the
   publication gate is permanent. Post-stop inspection is not a live health poll/reconnect/retry.

Stopping can race processing of RESULT_ACK. A non-ACKED inspector result is NO_GO, even if Backend
already succeeded; preserve evidence and reconcile. No delay, packet PUBACK or CLI return is treated
as a durable ACK guarantee. Cleanup requests and inspection are one-shot. Cleanup never replaces an
original acceptance error. Successful physical cleanup is idempotent; uncertain cleanup remains
CLEANUP_REQUIRED and is never blindly rerun. Stop/wait budgets are 20/20 seconds, metadata 5, Agent
down/observer waits 12/12, launch wait 5, ACK inspection 5 (at most 79 seconds sequential including
inspection). Acceptance still has its shorter deadline; the native Agent hard bound remains in force.

The existing H2 production outbox/inbox test now uses this binding with **simulated native observations**,
fresh production-generated IDs, transaction-commit-before-ACK and duplicate deliveries. No transport,
endpoint, production behavior, migration or C7 code/evidence changed. Simulation cannot prove live ROS.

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

## Offline verification — executable Mac commands

```sh
python3 -B scripts/c8.py offline
python3 -B scripts/c8.py check
git diff --check
```

Defaults point to the three supplied external directories. Optional Backend flags are `--robot-source`,
`--agent-supplement`, `--observation-source`; equivalent source-only environment variables are
C8_ROBOT_SOURCE, C8_AGENT_SUPPLEMENT, C8_OBSERVATION_SOURCE. Archive siblings must remain available.
`check` verifies 46 entries / 41 effective files / ten Agent modules and intentionally exits 2 / NO_GO.
`run/cancel/fenced` refuse before starting anything. `export-list` retains the historical nine-module
supplement manifest, which is fully satisfied. Do not reuse C7 Mock lifecycle/observer commands.
Maven runs `-o` with allowlisted environment, disabled .env imports and isolated in-memory H2 tests;
no PostgreSQL, socket listener or live transport test is selected.

Current selected result: **92 Java + 47 Backend Python + 11 upstream Agent + 93 upstream Gateway Python PASS**, zero
failures/errors/skips in these selections. Java includes twelve observation coordination tests:
owned success/one-shot cleanup, source interlock, readiness timeout, mismatched IDs/types, snapshot
replay/staleness/identity/epoch loss, observer/custody loss, ACK hash/mapping/failure, pending-WAL-style
inspector refusal, stop timeout, wrong container/restarts/OOM, Agent identity/exit/launch timeout,
primary-error retention and post-stop deadline/publication fencing. Pending WAL is a simulated CLI
failure here, not an actual runtime journal inspection. Python includes source/overlay/CLI tests plus
two essential checks for exact dependency versions and complete, explicitly excluded Mac test selection.
Existing C7/MQTT and V1–V39 regressions pass. `git diff --check` passes; source hashes remain unchanged.

The eleven unchanged upstream Agent tests run actual admission/registry/dispatcher/ConditionStep/
StepResult/pipeline code with exported fake ROS/manual executor/sleep. The same three normal/historical
Agent tests remain unselected (missing agent_node.py/setup.py/realtime_protocol.py outside the WAIT
closure). No additional Agent runtime source is missing.

**Gateway dependency blocker resolved for this task:** user explicitly approved only jsonschema==4.19.2,
PyYAML==6.0.2, paho-mqtt==2.1.0 and required dependencies in a disposable /private/tmp venv. Installed
versions were verified; `pip check` passed. Runtime dependencies resolved to attrs 26.1.0,
jsonschema-specifications 2025.9.1, referencing 0.37.0 and rpds-py 2026.9.1. These are this Mac's resolved
versions, not new Robot pins. PyYAML built for existing Python 3.14.6; no global/project environment
or Robot source was modified. The disposable environment was removed after testing; useful logs
remain outside Git. Exact summaries: [c8-upstream-verification.json](c8-upstream-verification.json).

| Exported Gateway suite | Passed on Mac |
| --- | --- |
| Protocol (actual Backend schema reference) | 12 |
| Engine/durability/recovery | 29 |
| Config/authority/ROS containment/actual pipeline | 14 |
| Real pinned Paho API with mocked client/network | 13 |
| C8 including actual WAIT → ACKED and lossless IDs | 15 |
| Portable observation/ACK/WAL/ownership cases using synthetic temporary SQLite | 10 |
| Total selected | **93; zero failures/errors/skips** |

Full Gateway discovery is still **incomplete**: six named Linux/owner-path tests and five deployment
tests were not selected, not counted as passes/skips. The six exact names/reasons are in the JSON
summary and runner output; Mac lacks pidfd APIs and real /proc, and the fixed Agent owner path must
not be touched to fake coverage. Deployment tests require six unexported source templates listed in
the summary; `test_journal.py` is also unexported, with no certified count. No Linux API stub,
validator replacement or synthetic deployment file was introduced. Source-reported Robot counts are
historical, not a reproduced full-suite result here.

With an approved pinned environment, `scripts/c8_upstream.py --require-gateway` runs the selection
then returns **2 / NO_GO** for the unresolved full-suite coverage. `scripts/c8.py offline` reports only
selected tests passing and never grants live readiness. See the preflight plan for exact temporary
environment commands and cleanup. Existing system Python remains without these dependencies after
cleanup; do not silently install them on a future invocation.

## Future Pi interfaces — verified syntax, NOT authorized or executed

Use the authoritative Pi repository `/home/hsmibot/GFA26SE22-HSMIBot` and the **new** Robot runbook.
First separately authorize live operations, verify stopped baseline/benign retained ROS PID1, stage
exact reviewed pure source/XML/helpers, provision fresh private C8 evidence/state, bind committed
Backend IDs and review enabled/authority configuration. Never overwrite existing state or credentials.
The new Compose opts into `--observation-dir /tmp/c8-observation`; do not silently use the old image.

The retained Agent launch interface is unchanged:

```sh
docker exec -u ubuntu -e HSMIBOT_C8_LIVE_APPROVED=YES -e ROS_DOMAIN_ID=78 -e ROS_LOCALHOST_ONLY=0 -e RMW_IMPLEMENTATION=rmw_cyclonedds_cpp -e CYCLONEDDS_URI=file:///tmp/hsmibot-c8-cyclonedds.xml gfa26se22-hsmibot-ros timeout --signal=TERM --kill-after=5s 90s bash /tmp/hsmibot-c8-agent.sh
```

In another terminal, attach before Backend delivery and retain both foreground launch status and
observer job/status. The first event supplies original C8_AGENT_PID/C8_AGENT_START:

```sh
docker exec -u ubuntu gfa26se22-hsmibot-ros python3 -B /tmp/hsmibot-c8-agent-owner.py observe --timeout 95 > "$C8_EVIDENCE_DIR/agent-observation.jsonl" &
C8_AGENT_OBSERVER_JOB=$!
docker compose -p hsmibot-c8 -f ops/mqtt/compose.c8.yaml --profile c8-wait up --no-deps -d robot-mqtt-gateway
C8_GATEWAY_ID=$(docker inspect --format '{{.Id}}' hsmibot-c8-mqtt-gateway)
C8_GATEWAY_STARTED_AT=$(docker inspect --format '{{.State.StartedAt}}' "$C8_GATEWAY_ID")
docker cp ops/mqtt/c8_observe.py "$C8_GATEWAY_ID:/tmp/c8-observe.py"
docker exec -u 10001 "$C8_GATEWAY_ID" python3 -B /tmp/c8-observe.py ready --directory /tmp/c8-observation --ids "$C8_COMMAND_ID" "$C8_WORKFLOW_RUN_ID" "$C8_STEP_RUN_ID"
```

Pin the returned instance and both full container IDs. Recheck the same ready command with
`--instance "$C8_GATEWAY_INSTANCE"` immediately before start. The Backend binding targets immutable
IDs for exec; the runbook's container name is used only when initially establishing that custody.
There is no enabled Mac live command: `python3 -B scripts/c8.py run` intentionally refuses.

After Backend completion or any failure, first close its publication gate. Stop/wait Gateway, signal
only original Agent, keep observer exit and launch status. All cleanup branches run even on failure:

```sh
timeout --signal=TERM --kill-after=2s 20s docker stop -t 15 "$C8_GATEWAY_ID"
timeout --signal=TERM --kill-after=2s 20s docker wait "$C8_GATEWAY_ID"
docker exec -u ubuntu gfa26se22-hsmibot-ros python3 -B /tmp/hsmibot-c8-agent-owner.py down --pid "$C8_AGENT_PID" --start "$C8_AGENT_START" --timeout 10
wait "$C8_AGENT_OBSERVER_JOB"
```

Retain the first acceptance failure and every cleanup error; do not use shell set -e to skip later
cleanup. A down exit 2 is resolvable only by retained matching pidfd exit plus successful launch status,
never by discovering a replacement owner. After stop collect the exact allowlisted Docker metadata
(the INSPECT_TEMPLATE in C8ObservationCoordinator / Robot runbook), then validate it using the native
`gateway-exited` CLI or the equivalent strict Backend metadata check. Never read `.Config.Env`:

```sh
PYTHONPATH=ros2_ws/src/robot_mqtt_gateway python3 -B ops/mqtt/c8_observe.py gateway-exited --metadata-file "$C8_EVIDENCE_DIR/gateway-exit.json" --container-id "$C8_GATEWAY_ID" --started-at "$C8_GATEWAY_STARTED_AT"
PYTHONPATH=ros2_ws/src/robot_mqtt_gateway python3 -B ops/mqtt/c8_observe.py acked --directory "$HSMIBOT_C8_STATE_DIR" --namespace 'hsmibot.tailefcec3.ts.net:8883/hsmibot/v1' --ids "$C8_COMMAND_ID" "$C8_WORKFLOW_RUN_ID" "$C8_STEP_RUN_ID"
```

The acked command runs host-side as the already authorized journal owner uid 10001, with reviewed
source/jsonschema available; no container is launched for inspection. Lack of that access or pending
WAL is NO_GO. Do not chmod/chown, construct a writer, bypass WAL or escalate automatically.

## Exact remaining C8-LIVE GO/NO-GO conditions and recovery

1. Explicit separate live authorization and an owned bounded Port/launcher implementation are still
   required. It must verify source precedence, original container/process identities, fresh local
   helper execution, exclusive principals/participants, observer continuity, command time budgets and
   evidence origin. Default blocked methods or arbitrary saved JSON cannot meet these conditions.
   No new Robot protocol/Agent modification is required by the verified observation interfaces.
2. The pinned Mac Gateway selection now passes, including transport and actual Agent → ACKED. Close
   remaining Linux/owner-path coverage in a reviewed isolated Linux fixture environment. Missing
   deployment sources and unexported test_journal.py must be obtained/reviewed if claiming full Gateway
   discovery; no missing template may be guessed. Mac success does not certify native pidfd behavior.
3. Verify current broker health/DNS/TLS/ACL, exclusive credentials and canonical DB ownership/history,
   clocks/authority expiry, ARM64 image containing 3785029, Humble/CycloneDDS compatibility, retained
   benign ROS container, exact staged closure and loopback two-node graph. Historical Robot runbook
   reports broker Exited(255), ROS Exited(137) and missing Paho verification; these are unresolved
   current-state checks, not assumptions that services are now running or repaired.
4. Use only a fresh committed Backend tuple and isolated C8 workflow/run scope, exact WAIT integer 1,
   dedicated persistent state and fresh transient snapshot/evidence directories. The operator-reported
   disabled/null-ID staging config must remain disabled until all live gates pass. No C7 IDs/evidence,
   mock/synthetic success adapter, hardware action, direct terminal publication or blind retry.
5. The following are acceptance evidence, not pre-run requirements: all four matching MQTT v1 messages, production durable terminal state/one attempt,
   actual ROS event/private-ID mapping, successful post-stop ACKED hash inspection, exact-container
   clean exit, original pidfd exit and foreground launch status. Inspectors retain
   live_execution_verified=false: only this combined owned evidence can establish live acceptance.

On any timeout/cancellation/termination/uncertain command, fence only the recorded Backend scope;
keep the primary error plus cleanup failures. SIGKILL recovery must be MQTT-disabled, resolve the
unique fixture scope, cancel nonterminal work and verify no scoped QUEUED/DELIVERED command. Backend
fencing alone is not native cleanup. Preserve journal/WAL/tombstones, snapshot/evidence and C7 data;
never delete locks/state, compose down, broad kill/pkill, reset sequences, change credentials or resume
C7 as rollback. Restore external enabled=false and leave Gateway stopped/restart disabled under the
separate live authorization. Restore the retained ROS container to stopped only if this C8 session
started it and no other owner adopted it. The future launcher must close Backend MQTT/application
before releasing the canonical database ownership lock. A new attempt requires new Backend IDs and
all gates again.
