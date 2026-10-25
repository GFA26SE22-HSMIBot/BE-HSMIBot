# C8 Backend handoff preparation — 2026-10-26

**NO_GO.** This change prepares and tests Backend orchestration offline. It does not authorize or
implement an executable live launcher. Native Gateway/ROS contracts are not available on this Mac.
`scripts/c8.py check`, `run`, `cancel` and `fenced` deliberately exit **2**, before any connection,
process launch, configuration access or database write. Configuration and environment flags cannot
override this interlock. Do not replace it with a Boolean “ready” file or a C7 evidence adapter.

Backend baseline: `20fd9ead7b638a1ad536823196f1c257ca9fb0bd`, branch
`feat/mqtt-robot-integration`. The authoritative Robot baseline supplied by the operator is
`d4bb6548e174a83a2790923e0ade2aa4ae7aa1c3` at
`/home/hsmibot/GFA26SE22-HSMIBot` on Pi host `hsmibot.tailefcec3.ts.net`, user `hsmibot`.
That commit and its source have **not** been independently inspected by this change.
The sibling `../HSMIBot` checkout is not authoritative for C8.

## Implemented preparation

All Java additions are test-scope and remain outside the production JAR. They share package `c7`
to reuse its package-private fixture/helpers without altering existing C7 source or behavior.

| File | Responsibility |
| --- | --- |
| `C8Session.java` | One-use lifecycle; exact WAIT validation; bounded readiness/result windows; ID/lease checks; one prepare/publication; independent cleanup branches |
| `C8Backend.java` | Existing `C7Fixtures`, `WorkflowRunService`, `MqttCommandService`, `MqttOutbox` and `MqttInbound`; scoped guard; persisted terminal checks; cancellation; shared PostgreSQL ownership lock helper |
| `C8Attempt.java` | Fresh external private directory; exclusive consumed marker; scope before run creation; committed handoff; retained cleanup status |
| `scripts/c8.py` | Network-offline test command and unconditional live interlock |

`RobotSide` and `Permit` are **internal Java test seams**, not a Gateway wire contract or readiness
file schema. Offline fakes cannot be selected by CLI, environment, reflection or private JSON config.
There is no native readiness parser, evidence converter, Pi process controller or live Spring launcher.
Those parts remain blocked pending the source export below. Do not call this production-ready.

The Backend port creates a fresh verified fictitious owner, House, Robot and DRAFT one-second WAIT
definition using the existing C7 fixture implementation, then creates the run through the existing
transactional production service. It does not activate a fake definition, insert run/step/command IDs,
publish from a CLI, synthesize a result or alter the protocol. A failed create rolls back its new
fixture and run together. It rejects an ambient transaction so returned handoff IDs are committed.

Isolation uses a **new workflow fixture/run scope in the canonical C41 database**, not reset sequences
or a copied database. This preserves the numeric identity namespace used by robot deduplication.
The production outbox normally scans pending rows across runs; the C8 guard instead exposes only the
new command, and blocks other inbound IDs before the production inbox. Cancellation uses only the
unique fixture's workflow. Previous C7 rows and evidence are never reset, updated or reclassified.
The offline tests use a separate disposable H2 database, not C41.

The normal production MQTT retry policy is unchanged. The C8 guard allows at most one production
prepare transaction and one command publication during this attempt. A null/failed/ambiguous prepare,
lost start response or failed publication cannot cause a blind second attempt. Duplicate inbound
receipts/results remain the production inbox's responsibility; an identical result can reproduce
RESULT_ACK without executing again. The one-shot policy is intentionally conservative for C8.

## Missing non-sensitive Robot contracts

Supply a read-only source export outside Backend Git, pinned to the Robot commit above. Do not export
`/etc/hsmibot-c8`, actual `gateway.json`, credentials, certificates/private keys, journals or evidence.
Required source inventory:

- `ops/mqtt/C8-WAIT-GATEWAY.md`
- `ops/mqtt/gateway.c8.json.example`, `compose.c8.yaml`
- `ops/mqtt/c8-agent.sh`, `c8_agent_owner.py`, `c8_preflight.py`, `cyclonedds.c8.xml`
- `ros2_ws/src/robot_agent/robot_agent/wait_only_test_node.py`
- Python Gateway implementation under `ros2_ws/src/robot_mqtt_gateway/`, its referenced launch/entry
  points, and referenced ROS `.msg` definitions. Start with source only; include another helper only
  if these files import it for readiness, validation, journal or result handling.

The export must resolve these questions before any live implementation is enabled:

1. Native readiness event/status format and producer; proof of MQTT 5 successful CONNACK and QoS 1
   SUBACK on exactly commands/result-acks; connection epoch, timestamps and freshness semantics.
2. Native Gateway singleton lease/owner identity, WAIT Agent owner token or equivalent, mutual
   exclusion with normal agents and mock clients, lease loss detection and disconnect behavior.
3. Actual handoff/config mechanism for committed command/run/step IDs and expiry; how
   `expected_command_ids=null` transitions to one exact command; startup, enable and disarm semantics.
4. ROS command/result message fields and topics, exact run/step/command mapping, DDS Domain 78 loopback
   setup, one WAIT execution, monotonic elapsed time and provenance from the real Agent callback.
5. Gateway journal dedupe key/fingerprint, restart ambiguity policy, native evidence events and
   durable RESULT_ACK receipt, bounded retransmission and cleanup confirmation.
6. Exact launch, preflight, stop and reconciliation CLI arguments, compose service names and
   ownership-safe process/container termination rules. A file name is insufficient evidence of a CLI.

No SSH was used to retrieve this information. ARM64 build/dependency checks and disabled staging state
are operator-reported facts, not readiness evidence for the new Backend run.

## Offline commands — Mac, executable now

From the Backend repository:

```sh
python3 -B scripts/c8.py offline
git diff --check
python3 -B scripts/c8.py check
```

The first command runs Python coordination tests and explicitly selected Java in-process tests.
Maven uses `-o`; environment allowlisting excludes staging DB/MQTT, Spring and JVM/Maven overrides;
`.env` import is disabled. No `scripts/c7.py offline` invocation: that command includes real
PostgreSQL inspection/tests and is outside this task's execution boundary.
No TLS socket fixture or web listener test is selected. H2 contexts are mock-web test contexts.
The final command is expected to exit **2 / NO_GO**, even when all offline tests pass.

Final verification on 2026-10-26: **55 Java + 30 Python tests passed; 0 failures, errors or skips**.
This includes 21 new C8 Java tests and 3 new Python tests, plus C7/MQTT regressions. Java reports:
`target/surefire-reports`. `git diff --check` passed. Native robot/live E2E tests were not run.

An initial broader regression selection contained the existing local TLS fixture and application
restart/listener tests. Both were blocked by the sandbox's socket restrictions. They were removed
from this C8 target; no live broker, C41 database, Pi runtime or hardware was involved. New C8 tests
use recording wires and simulated internal permits only; these are not robot execution evidence.

## Future C8-LIVE commands and ordering

**There is currently no valid complete Mac/Pi live command sequence.** Inventing launch arguments or
copying C7 Mock commands would violate the handoff requirement. The following exact Mac entry points
exist, but intentionally refuse execution until a reviewed native binding and launcher are added:

```sh
python3 -B scripts/c8.py check
python3 -B scripts/c8.py run
python3 -B scripts/c8.py cancel
python3 -B scripts/c8.py fenced
```

On Pi the only exact source-location commands established by the supplied information are:

```sh
cd /home/hsmibot/GFA26SE22-HSMIBot
git branch --show-current
git rev-parse HEAD
```

Expected branch is `feat/mqtt-robot-integration`; expected commit is the full Robot SHA above.
No runtime command for `c8_preflight.py`, `c8-agent.sh` or compose is specified here: their arguments
and service names must come from the exported source. The remaining deliverable before GO is to
replace this blocked section with the exact verified two-terminal commands and connect the real
binding, not merely to set a config flag.

Required implementation/operation order once those contracts are verified and C8-LIVE separately
authorized:

1. Reserve a new private `hsmibot-c8-*` directory outside every Git checkout, mode 0700, initially
   empty. Consume it permanently via `C8Attempt.reserve`; take the same session-level PostgreSQL
   advisory lock as C7 (`70820261024`) using `C8Backend.claim`. Hold/check that connection throughout
   the session. Also prove exclusive broker credentials, one active Backend, no Mock and one native
   Gateway/Agent owner. The advisory lock alone cannot fence an uncooperative credential holder.
2. Read-only verify C41 DB identity/history and pending work with MQTT disabled. This checkout
   contains V39 and C7's checker requires 39 checksummed migrations, while the task only establishes
   V38 successful. Resolve that inventory difference explicitly; never auto-migrate, repair or reset
   C7 data as part of C8 startup. No PostgreSQL inspection was performed in this task.
3. Install the C8 guard before enabling any production MQTT scheduler/inbound bean; suppress historical
   `WorkflowEventPublisher.publishPending` through the existing C7 helper. Keep schedulers, recovery,
   media/face/map cleanup disabled. Bind only localhost if an HTTP listener is later required.
   Provision the existing C7 fixture in a disabled context if needed for MQTT's numeric robot mapping;
   persist its unique scope before commit/any create request. The current offline port provisions
   fixture+run together; a future two-context launcher must pass that same scope without creating
   another fixture (`C8Backend` accepts a prepared fixture and checks its numeric mapping). It must
   test its crash windows before enabling live execution.
4. Create exactly one queued run, persist the Backend fixture scope before invoking create, resolve
   ambiguous create by that scope, and export the actual committed command and IDs once. Never import
   C7 IDs or restart a consumed directory. `C8Attempt` provides the private markers; the future launcher
   must wire them to creation/shutdown and make scope recovery executable.
5. Hand off those IDs/expiry through the verified native mechanism. The operator-reported current Pi
   config (`enabled=false`, `expected_command_ids=null`) is NO_GO. Only an authorized subsequent live
   task may change it to the exact fresh command. Verify native ownership, DDS/Agent identity,
   readiness, subscriptions, clocks and the command allowlist; do not use Mock readiness.
6. Recheck committed QUEUED state, zero attempts, owner health and freshness immediately before the
   one production start. Internal Backend limits: readiness 30 seconds; start requires readiness age
   <2 seconds, no future timestamp, >10 seconds of command/owner validity, owner validity <=120 seconds.
   Result wait is 20 seconds; publication stops 2 seconds before owner/command expiry. Native shorter
   bounds take precedence. Polls must be bounded/nonblocking; the launcher must enforce this on I/O.
7. Observe the four native MQTT messages, compare the exact committed command, verify independent
   durable Backend state before RESULT_ACK, and wait for native Gateway journal confirmation of ACK.
   Install SIGINT/SIGTERM and process/lease monitoring that closes publication before scoped cancel,
   including startup and partially dispatched failure windows. SIGKILL cannot run a shutdown hook:
   recovery must remain MQTT-disabled and never reconnect/replay the old outbox.

## GO/NO-GO and evidence

Every item below must pass; none is waived by offline test success:

- Source export verified and native binding/launcher implemented and tested, including bounded
  external I/O, signal cleanup, owned process checks and crash recovery. Exact Pi commands documented.
- Separate live authorization; authoritative Robot baseline; clocks synchronized; one Backend principal,
  one Gateway owner, one WAIT-only Agent owner, no normal Agent, Mock, navigation or hardware process.
- C41 schema compatibility, canonical sequences and prior C7 scope/evidence preservation confirmed;
  new private consumed scope; matching committed positive 64-bit IDs and exact integer WAIT input.
- Broker TLS hostname/CA/ACL verified, separate robot credentials mounted privately, one session per
  principal; no retained messages, queued old command or incompatible robot journal namespace.
- Native Gateway ready and enabled for only that command; exact ROS subscriptions and ownership;
  no motors, navigation, camera, sensors or other hardware-capable action path enabled.

Retain private, timestamped raw evidence and hashes for: Backend consumed marker/scope/handoff;
native ownership/readiness/connection epoch; COMMAND; COMMAND_ACK `RECEIVED`; real ROS WAIT receipt,
one execution with >=1000 ms monotonic elapsed time and matching StepResult; Gateway immutable result
publication; STEP_RESULT `SUCCEEDED`, output `{"duration_seconds":1}`, error null; Backend committed
WorkflowRun/TaskRun/StepRun `SUCCEEDED`, one receipt/result fingerprint, command `ACKED`, attempts=1;
RESULT_ACK `ACCEPTED`; Gateway's durable ACK observation; all cleanup confirmations.
MQTT flags are QoS 1 / retain false and all four messages carry identical IDs/robot/schema version.
A broker PUBACK, Backend success alone or a synthesized JSON summary cannot establish C8 success.

## Shutdown and recovery

On success: retain Backend commit/ACK and native Gateway ACK evidence, close the C8 publication gate,
disarm/stop the owned Gateway through its verified native procedure, stop/release the owned WAIT Agent,
close Backend MQTT/application, then release the DB ownership lock. Stop the broker last only if owned
and authorized for this session. Keep the Gateway disabled after cleanup; preserve journals/tombstones.

On timeout, stale/incorrect readiness, mismatched IDs, connection/owner loss, Backend termination,
ambiguous start/dispatch or missing application ACK: close the gate first; attempt scoped production
cancel+fence independently of native Gateway/Agent cleanup. Confirm Backend stopped before starting any
MQTT-disabled recovery context. Never kill an unrelated PID/container or treat cancellation as proof
of a physical stop. If any fence fails, retain `CLEANUP_REQUIRED`, leave live execution NO_GO and stop
automatic work. `BACKEND_FENCED` alone does not prove native cleanup.

Recovery must load the recorded unique fixture scope (even when HTTP/service create had no response),
query its run/command in the canonical database, cancel only nonterminal work through the existing
state machine and verify no QUEUED/DELIVERED scoped command remains. Do not fabricate success, send a
manual result, clear robot dedupe records, reset sequences or re-enable/retry the old command. After
ambiguous execution compare native journals and Backend persisted state; retain unresolved evidence
for operator review. A new attempt requires fresh IDs, a fresh directory and renewed readiness gates.
Executable native recovery and Mac cancellation commands remain blocked pending the source contracts.

No production endpoint, OpenAPI contract, MQTT protocol or database migration changes in this task.
