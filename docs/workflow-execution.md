> Historical v39 reference. The current implementation is [Mission-only MQTT v2](mission-only-runtime.md); these v1 activation instructions are not valid for the current code.

# Workflow Backend execution — phase 1

Baseline: GFA Robot–BE–FE handover 2026-10-16, sections 3–5, 7, 10,
12–14, 17 and 23. This implementation changes Backend only. No Gateway,
ROS/Robot, FE, hardware, production DB migration, or physical E2E is included.

## Scope and capabilities

Existing shared Definition/Version, House Workflow/Task/Step, Binding, ownership,
and immutable activation/version rules are retained. `GET /api/workflow-capabilities`
retains its previous fields and adds `executionContractVersion` and the twelve
standard action entries. `executable` means a BE handler is installed, not that a
robot is online, configured, or hardware-verified. Only NAVIGATE/MOVE_TO_POINT
executes in this phase. Other action handlers, condition branches, NOTIFY delivery,
media and voice are future phases; NOTIFY must remain Backend-owned.

Definition validation remains stricter than the business catalog: the existing
NAVIGATE definition rules are retained. A catalog entry alone does not enable its
params/modes in Definition or authorize execution. Never merge unverified robot
snapshot enums into a public schema. Existing valid DOCK definitions can still be
stored/bound but cannot be run by this executor; PATROL_ZONE runs as described in
`mission-only-runtime.md`.

Before accepting a bound Mission, validate every ENABLED step, current House Map
and resources, permission, Binding/Version state, and port configuration. Reject
unsupported actions before any step dispatch. Runtime v1 rejects nonempty variable,
input/output mapping contracts and nonzero retry counts. Disabled steps/tasks are
snapshotted and SKIPPED. Enabled tasks execute in sequence; any step failure stops
the Mission, including tasks marked optional. No automatic navigation retry or
optional-task failure continuation is implemented.

## API

- `POST /api/houses/{houseId}/missions`: existing create payload. Bound Missions
  reserve the robot atomically and persist the immutable execution snapshot and
  runtime Task/Step rows. Optional `Idempotency-Key` is 1–128 ASCII characters
  from letters, digits, `_ . : -`, scoped to robot + requesting account. Identical
  replay returns the original Mission (201); changed payload returns 409
  MISSION_REQUEST_KEY_CONFLICT. Membership is checked on every request.
- A request without a key is a new request. A busy or unreconciled robot rejects
  it. No Mission queue is provided. QUEUED means a single reserved Mission waiting
  for explicit start, not an automatic dispatch scheduler.
- `POST /api/missions/{missionId}/start`: start a bound, executable QUEUED Mission.
  Repeat start returns 409 without dispatching twice. RUNNING means BE orchestration
  started; the current Step remains DISPATCHED until a genuine robot running signal
  or terminal result exists. This phase has no robot progress event input.
- `POST /api/missions/{missionId}/cancel`: queued/never-dispatched Mission cancels
  locally. A dispatched Mission becomes CANCEL_REQUESTED until terminal result;
  transport failure becomes RECONCILING. Cancel ACK does not finish a Step.
- `/pause` and `/resume`: return 409 MISSION_PAUSE_UNSUPPORTED after authorization;
  no database-only imitation of physical pause/resume.
- `GET /api/missions/{missionId}/execution`: snapshot, tasks, steps, dispatch IDs,
  deadlines and reconstructed RAM context. Step input/output are JSON strings.
- `GET /api/missions/{missionId}/execution/history`: paginated dispatch/result/cancel/
  reconciliation history, ordered by increasing ID regardless of requested sort.
  Existing Mission history/list endpoints retain their response envelopes.

The new read endpoints require current House HISTORY policy, same as existing
history APIs. OWNER controls House Missions; MEMBER controls only their own bound
Missions while member execution permission remains enabled. ADMIN has no House
access. Binding changes/withdrawal block new admissions; execution already admitted
uses its frozen snapshot. No public result-injection or force-release endpoint exists.

OWNER's pre-existing manual create API remains for legacy event/history use, but
Mission without an execution run/Binding cannot start. Queued legacy rows do not
reserve a robot because they have no executable plan. RUNNING/PAUSED legacy rows
block new admissions until separately reconciled; they cannot be cancelled by
merely changing DB state. No legacy Mission is automatically converted or executed.

## Robot port and translation

`RobotExecutionPort` is a Backend boundary, not a live transport. Default adapter
reports unavailable; creating/starting an executable Mission returns 503
ROBOT_EXECUTION_UNAVAILABLE. Test mocks live only in test sources.

`available(robotId)` is a local configuration check; it must not do network I/O.
`dispatch` and `cancel` run outside the DB transaction and must have bounded delivery
time. A future authenticated adapter delivers terminal events to
`WorkflowExecutor.accept(Result)` outside a caller transaction. Returning from
`dispatch` means transport handoff, not physical execution or completion.

The internal command has dispatch ID and robot ID outside the ROS payload:

```json
{
  "workflow_id": "<unique execution UUID, not template ID>",
  "step_id": "step-<mission_step_id>",
  "type": "NAVIGATE",
  "action": "MOVE_TO_POINT",
  "params": {
    "endpoint_id": "EP_START",
    "max_speed": 0.15,
    "timeout_seconds": 120
  }
}
```

Workflow `staticConfig` uses `endpointKey` and optional `maxSpeed` (0,01–0,20 m/s). The Backend resolves the key to a pose, then the transport payload becomes ROS/Robot `endpoint_id`; optional `maxSpeed` becomes
`max_speed`. Timeout defaults to 120 seconds if the definition omits it. Result
wait deadline adds 10 seconds network grace. Map ID/key/frame and the resolved
Binding/workflow definition are frozen at creation. This is not proof the robot
has the same Map: a future real adapter must check capability and map compatibility.

Results correlate by dispatch ID + robot + run + execution Step ID. Robot
SUCCEEDED maps to BE COMPLETED; CANCELED maps to CANCELLED; FAILED stays FAILED.
Terminal outputs/errors are stored with the original result. Results are capped at
256 KiB. Unknown dispatch IDs are ignored; incorrect correlation and duplicate or
conflicting terminal results are journaled and cannot overwrite a stored terminal
outcome. Successful final step can win a cancel race; pending steps are cancelled
when the current step succeeds after a cancel intent. Nonterminal statuses are
not accepted as terminal results.

## Persistence, locks and uncertainty

Transactions lock House -> Robot -> Mission. `robot_execution_reservation` has a
primary key on robot and unique Mission, providing a persistent reservation. One
step dispatch per runtime Step is enforced; PostgreSQL additionally enforces at
most one unresolved dispatch per robot. Physical I/O never holds these DB locks.

The dispatch intent is committed before calling the port. If delivery throws,
Backend cannot assume the command was not sent: Mission/Step enter RECONCILING,
reservation remains. A crash between commit and I/O is handled the same way.
Timeout never means the robot stopped. There is no blind resend or reservation TTL.

On application startup, unfinished dispatches become RECONCILING without replay.
Queued reservations remain queued for explicit start. Terminal matching late results
can resolve a pending execution and safely release the reservation. Successful
reconciliation can continue the next frozen step unless cancellation was requested.
Without evidence, reservation remains; operators must not directly delete it to
resume work. An authenticated state-query/idle-proof reconciliation protocol is a
future Gateway concern; there is no force-release API in this phase.

A request-local `WorkflowContext` is reconstructed from stored step outputs. Initial
variables, definitions, resolved params, input/output and execution history remain
in DB, not a separate WORKFLOW_CONTEXT table. Branch decisions will be journaled
when CONDITION execution is introduced. Runtime Task/Step preserve their original
logical definition FKs, while execution reads the frozen snapshot, not mutable
Binding configuration.

Recovery worker defaults on; scan interval `app.workflow.timeout-scan-ms=5000`.
Tests disable it with `app.workflow.recovery-enabled=false` and invoke recovery
explicitly. Deployment currently assumes **one Backend executor instance**. The
startup recovery procedure is not a multi-instance leader/lease protocol.

## Migration and verification

V19 is additive. Do not edit earlier migrations or baseline an existing database
without schema reconciliation. Existing `.env` and Flyway enablement are unchanged.
V19 adds run/idempotency metadata, Step action, reservation, dispatch journal and
execution history. PostgreSQL constraints/triggers protect run/request identity,
terminal dispatch results and cross-Mission/robot/step associations.

Run H2/unit suites with `mvn -o test`. PostgreSQL suites opt in using
`PG_AUTH_TEST_URL`, `PG_AUTH_TEST_USERNAME`, `PG_AUTH_TEST_PASSWORD`, creating and
removing uniquely named test schemas. Point these only to a dedicated test DB.
`PostgresWorkflowExecutionIntegrationTest` covers migration/ORM validation,
concurrent admission, sequential steps, terminal failure, uncertainty, recovery,
cancel races, idempotency, late/duplicate/conflicting results, and DB invariants.
These checks prove Backend behavior with a mock port, not movement or hardware E2E.

### Verification recorded 2026-10-18

- Full Backend `clean test` with opt-in PostgreSQL on a dedicated temporary local
  PostgreSQL 18.6 cluster: 293 tests, 0 failures/errors/skips.
- After final handler-registry, DTO documentation and stale-result refinements,
  reran the seven affected suites: 86 tests, 0 failures/errors/skips, including
  28 PostgreSQL runtime tests and OpenAPI JSON/YAML checks. These counts overlap
  the full run; do not add them as distinct tests.
- V1–V19 migrated only in isolated test schemas; Hibernate validation and DB
  reservation/dispatch/identity constraints passed. Temporary server was stopped.
- No application DB migration, real robot dispatch, FE or hardware verification.
