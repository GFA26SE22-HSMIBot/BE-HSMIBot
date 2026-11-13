# Workflow & Mission Audit (Phase 1)

Scope: BE-HSMIBot, FE-Web-HSMIBot, FE-Mobile-HSMIBot, HSMIBot (RPi5 / ROS 2 / Nav2 / Gateway).
Snapshot: all four repositories on `main`, synchronized with `origin/main` before the audit
(BE `8e8fdf3`, Web `92b94cc`, Mobile `b52ff3d`, Robot `f9adf7f` after a fast-forward from `9a90973`).
The requested workspace path `~/MyComputer/CapstoneFa26/` does not exist on this machine; the four
repositories live in `/home/hau/Documents/SEP490/`.

Evidence levels used below:

- **[source]** verified by reading the source at the snapshot above.
- **[tests]** covered by an existing automated test in the repository (named).
- **[live]** verified on a running system. Nothing in this audit is live-verified: no broker, ROS
  graph, Nav2 or robot was started.
- **[not verified]** stated by documentation or inferred; not confirmed in source or tests.

---

## 1. Current architecture summary

```
FE-Web / FE-Mobile ──REST/STOMP──► Backend (Spring Boot, PostgreSQL, Flyway)
                                     │  Mission = execution aggregate (immutable workflow snapshot)
                                     │  GatewayCommand outbox ──MQTT v2 WORKFLOW──► Robot Gateway (FULL)
                                     ◄── COMMAND_ACK / STEP_RESULT / TELEMETRY ────┘   │
                                                                                      ▼
                                                     robot_agent NavigationExecution → Nav2 NavigateToPose
```

- Backend is the only workflow authority **[source]** (`docs/mission-only-runtime.md`,
  `mission/execution/MissionExecutionService`). The Robot receives already-resolved commands only.
- One Mission runs at a time per Robot; QUEUED missions wait their turn (`releaseQueue`) **[source]**.
- Robot steps are batched: the first Robot step sends every remaining Robot step up to the next
  `CHECK_IF` in one `WORKFLOW` message (`dispatchWorkflow`) **[source]**, **[tests]**
  `MissionMultiStepIntegrationTest.navigationStepsTravelInTheWorkflowMessageWithoutALease`.
- Robot FULL Gateway (`robot_mqtt_gateway/full_engine.py`, `full_ros.py`) executes them strictly in
  order from a durable journal, 20 Hz tick, motor lease renewed only while a Nav2 goal is active **[source]**.

## 2. Backend Workflow / Mission analysis

| Concern | Finding | Evidence |
|---|---|---|
| Workflow definition | `Workflow` → `WorkflowTask` → `TaskStep` (`stepType`, `action`, `staticConfig` JSON, `timeoutSeconds`, `retryCount`, status ENABLED/DISABLED) | [source] `workflow/entity/*`, `WorkflowService` |
| Versioning | DRAFT → ACTIVE → INACTIVE/ARCHIVED, `previousWorkflow` chain; ACTIVE is immutable; delete refused once used | [source] `WorkflowService.update/delete/editable` |
| Validation | `WorkflowService.validation()` validates NAVIGATE steps inline and delegates others to handlers; zone/endpoint existence checked against the bound map (`WORKFLOW_ENDPOINT_NOT_FOUND`) | [source], [tests] `MultiMapIntegrationTest` |
| Map binding | Workflow optionally bound to a Map (`bindMap`); Mission must run on that Map being the Active Map (`ActiveMaps.requireMission/forMission`) | [source], [tests] `MultiMapIntegrationTest` |
| Mission creation | `initialize()` copies every Task/Step definition into `mission_task`/`mission_step.input_data` (snapshot); `mission.execution_snapshot` jsonb holds the workflow view | [source] |
| Start | `run()`: validate all enabled steps with their handler, require Active Map, MQTT configured, idle configuration sync, pre-resolve every Robot target (`robot(v).command`), then RUNNING + `advance()` | [source], [tests] `MissionMultiStepIntegrationTest.startValidatesEveryStepBeforeAnythingRuns` |
| State machine | Mission QUEUED→RUNNING→COMPLETED/FAILED/CANCELLED, plus CANCEL_REQUESTED and RECONCILING; Step PENDING→QUEUED→DISPATCHED→RUNNING→COMPLETED/FAILED/CANCELLED/SKIPPED/RECONCILING | [source], [tests] `MissionStateMachineTest` |
| Branching | `CHECK_IF` executed by Backend (`CheckIfHandler`), targets CONTINUE / END / FAIL / step ref; skipped steps marked SKIPPED | [source], [tests] `MissionMultiStepIntegrationTest` |
| Timeout | Robot deadlines (`timeout_seconds`), Backend command validity (`expiresAt`, cumulative per batch); MOVE_TO_POINT only reserves a 60 s ACK window, never cancels after ACK | [source], [tests] `waitAfterMoveAddsItsOwnBudgetOntoTheEarlierCommand` |
| Retry | Step auto-retry not supported (handlers reject `retryCount≠0`); WORKFLOW message resend until COMMAND_ACK | [source] |
| Cancel | `cancelLocked`: unsent commands CANCELED, sent ones get MQTT CANCEL after commit; Mission stays CANCEL_REQUESTED until the Robot reports | [source], [tests] `MissionMultiStepIntegrationTest` (cancel cases) |
| Idempotency | `commandKey "mission-step:<id>"`, inbound `mqtt:result:<commandId>` receipts with payload hash, `MQTT_RESULT_CONFLICT` on mismatch | [source] `MqttCommandService` |
| Realtime | `HouseRealtimePublisher.missionStatus` and `step(..., mission.step.started|completed|failed)` over STOMP | [source] |
| REST | `POST /api/houses/{houseId}/missions`, `POST /api/missions/{id}/start|cancel`, `GET /api/missions/{id}`, `GET /api/missions/{id}/execution` | [source] `MissionController`, `MissionExecutionController` |
| Flyway | V1..V63; V52/V53 introduced zone↔endpoint order; next free version **V64** at audit time (upstream later took V64 for face gallery ACK; this work uses **V65**) | [source] |

## 3. Frontend Web Workflow / Mission analysis

- Live builder: `features/patrol/pages/WorkflowPanels.tsx` (+ `StepEditorDialog`) with client-side
  contract checks in `features/patrol/workflowContract.ts` **[source]**.
- WAIT editor is pinned to `WAIT_DURATION_SECONDS = 1` (mirrors the 1 s Robot contract) **[source]**.
- PATROL_ZONE already uses ordered Zone Endpoints; `ZoneEndpointOrderPanel.tsx` edits order via
  `PUT .../zones/{zoneId}/endpoints` **[source]**. `workflowContract.ts` rejects `pathPattern`/`coverageRequired`
  for PATROL_ZONE, but `WorkflowPanels.tsx` still carries dead ZIGZAG/WALL_FOLLOWING form state **[source]**.
- `features/patrol/workflow/RoutePreview.tsx` draws a **mock floorplan**, not the real map **[source]**.
- Mission monitoring: `MissionCoordinationPage.tsx` (`MissionDetailPanel`) lists steps/status from
  `GET /execution` and reloads on STOMP events; **no map, no robot pose, no planned route** **[source]**.
- Live pose/plan exists for Mapping/Navigation pages (`useLiveRobotStatus`) and can be reused **[source]**.
- DOCK appears in capabilities but has no usable editor path (`dockEndpointKey` alias only) **[source]**.

## 4. Mobile Workflow / Mission analysis

- `src/services/runtimeClient.ts` talks to the same Mission REST API **[source]**.
- `src/components/missions/MissionWorkspace.tsx`: list/monitor/start/cancel only; no workflow
  builder, no route or map **[source]**. Tests: `node --test test/*.test.ts` (19 pass at baseline) **[tests]**.

## 5. Robot Workflow / Step execution analysis

| Step | FULL Gateway behavior | Evidence |
|---|---|---|
| MOVE_TO_POINT | `full_protocol.parameters` (x,y,yaw,timeout_seconds 1..600, frame_id map, max_speed ≤0.2); admission checks map FREE cell (`config_sync.target_permitted`); Nav2 via `NavigationExecution` → `Nav2NavigationAdapter.move_to_point` which publishes `nav2_msgs/SpeedLimit` (absolute) on `/full/speed_limit` at goal start and resets after | [source], [tests] `test_full_navigation.py`, `test_full_ros_and_transport.py` |
| PATROL_ZONE | `patrol_parameters`: ordered waypoints (≤16, media_id each), `leg_timeout_seconds` ≤120, sensors, person check; legs one by one, at each stop READ_ENVIRONMENT then ANALYZE_VISION; **route loops back to the first waypoint** (`patrol_route`) | [source], [tests] `test_patrol.py` |
| DOCK | **Not in FULL `ACTIONS`** → `FULL_ACTION_UNSUPPORTED`. Only the legacy `robot_agent/steps/navigate.py::_dock` exists (navigate to a dock endpoint of the legacy world model); no docking action server, no charge-contact feedback | [source] |
| WAIT | Gateway-local, fixed **1 s** (`WAIT_SECONDS`), schema `duration_seconds const 1`, no motor lease | [source], [tests] `test_protocol.py`, `test_engine.py` |
| CHECK_IF | Not a Robot action (Backend only) | [source] |
| Dispatcher | Durable journal, strict order, one step at a time, `fence_pending` execution timeouts, failure cancels the rest of the workflow (`PREVIOUS_STEP_FAILED`) | [source], [tests] `test_engine.py` |
| Cancellation | CANCEL → motor lease zeroed, Nav2 cancel (`stop_cleanly`), `CANCELED_BY_BACKEND` | [source], [tests] `test_cancel.py` |
| Safety | DISARMED defaults, motor lease ≤0.25 s, watchdog, collision_monitor in chain, graph admission | [source] |
| Telemetry | pose (map frame), Nav2 plan (≤32 points), navigation status, localization, environment, mode, teleop caps; **no velocity, no current-waypoint index** | [source] `telemetry.py`, `MqttContract.telemetry` |

Legacy (non-FULL) `robot_agent` still contains ZIGZAG / WALL_FOLLOWING planners
(`planners/zigzag.py`, `planners/wall_following.py`, used by `steps/navigate.py::_patrol_zone`) **[source]**.
FULL forbids the legacy `robot_agent` node in its graph (`LEGACY_FORBIDDEN`), so these planners are
unreachable from a Backend Mission **[source]**.

## 6. Navigation / Endpoint / Zone analysis

- `Zone` (`mapping/entity/Zone.java`): `zoneType` ∈ {KEEP_OUT, SPEED, NO_STOP}, `boundaryData` polygon,
  `priority`, `restricted`, `speedLimit`, `allowedRobot`, `zoneKey`, `frameId`, `wallFollowingEnabled` **[source]**.
- **Zones may not overlap** (`MapGeometry.disjointInteriors`) and each zone has exactly one type **[source]**.
- `Endpoint` belongs to at most one Zone (`zoneId`) with explicit `zoneSequenceNo`; `ZoneEndpointResolver.endpoints(zone)`
  returns ACTIVE endpoints in that order **[source]**, **[tests]** `MissionPatrolZoneIntegrationTest`.
- Nav2 FULL stack: DWB `max_vel_x 0.2`, `max_speed_xy 0.2`, `max_vel_theta 0.5`; behavior_server
  `max_rotational_vel 0.5`; velocity_smoother mechanical ceiling 0.5 m/s / 0.8 rad/s; footprint
  0.30 × 0.25 m (circumradius ≈ 0.195 m) **[source]** `navigation/config/*.yaml`.
- No costmap Speed Filter, no Keepout Filter, no filter mask server configured **[source]**.
- Zone types are **not enforced during motion** anywhere today: KEEP_OUT/SPEED/NO_STOP are stored,
  synced to the Robot config document, but never limit a running goal **[source]**.

## 7. MQTT / Contract analysis

- MQTT v2 (`schemaVersion 2`), topics under `<prefix>/robots/hsmibot/` **[source]**.
- Three byte-identical schema copies: BE `docs/mqtt-v2.schema.json`, Robot
  `robot_mqtt_gateway/schema/mqtt-v2.schema.json`, Robot `docs/contracts/mqtt-v2/mqtt-v2.schema.json`
  (sha256 `6c7e1e9f…8147` at snapshot) **[source]**.
- Every COMMAND / STEP_RESULT must fit **4096 canonical bytes** (`protocol.MAX_BYTES`, `MqttContract.strict`);
  WORKFLOW ≤32 commands / 32768 bytes **[source]**.
- Robot validates action inputs in Python (`full_protocol`) and the envelope through a WAIT proxy
  against the shared schema; Backend validates success outputs in `MqttContract.successAction` and
  per-action in `MqttCommandService` **[source]**.

## 8. Existing implemented features

- Workflow CRUD, versioning, validation, map binding **[source][tests]**.
- Mission create / start / queue / cancel / history / realtime **[source][tests]**.
- MOVE_TO_POINT, PATROL_ZONE (ordered endpoints + sensing + person evidence), WAIT (1 s), CHECK_IF,
  READ_ENVIRONMENT, ANALYZE_VISION, PLAY_AUDIO, CAPTURE_MEDIA, LOG_EVENT, PUSH_ALERT **[source][tests]**.
- Zone/Endpoint editing with endpoint order **[source][tests]**.

## 9. Missing features

1. Unified **Mission Route Plan** (ordered targets across steps) – not persisted, not exposed.
2. Backend-side **endpoint-level progress** for PATROL_ZONE (only the final `stops[]`).
3. **Zone rule enforcement** during motion (SPEED limit, NO_STOP dwell rules, KEEP_OUT validation).
4. **WAIT longer than 1 s** (FE, BE and Robot all pinned to 1 s).
5. **DOCK** execution (no FULL action, no Backend handler).
6. Real-map **route visualization** in builder and mission monitor (Web), route/progress on Mobile.
7. A **route preview** API for a Workflow before a Mission exists.

## 10. Broken / incomplete flows

- `PATROL_ZONE(A) → PATROL_ZONE(B)` produces `A1..A4, A1, B1..B3, B1` because the Robot returns to
  the first waypoint of every patrol — contradicts the required `A1..A4 → B1..B3` unified order.
- `RoutePreview.tsx` shows mock geometry; nothing on screen reflects the real plan.
- Dead ZIGZAG/WALL_FOLLOWING form state in the Web builder can confuse authors.
- Zone/Endpoint edits during a RUNNING mission are re-read when a later batch is prepared
  (`PatrolZoneHandler.route`, `MoveToPointHandler.command` read the DB at prepare time) – the active
  Mission is not fully snapshotted.

## 11. Risks and contract mismatches

| Risk | Impact | Mitigation chosen (see architecture doc) |
|---|---|---|
| Changing WAIT duration touches the shared schema (`const 1`) | Old Robot rejects N>1 (fail-closed) | Robot first rollout; `1` stays byte-identical on the wire |
| Removing patrol loop-back changes Robot behavior | Existing workflows end at the last endpoint | Optional `return_to_start`; Robot default unchanged (true); Backend sends `false` unless configured |
| Speed zones need Robot-side spatial enforcement | Additive optional `speed_zones` input | Sent only when SPEED zones exist; Robot rejects unknown keys (old Robot fails closed) |
| 4096-byte command envelope | Large polygons could overflow | Polygons reduced to ≤8 vertices (convex hull / min-area rectangle, over-approximation), ≤8 zones per command |
| DOCK cannot be verified as real docking | Misleading "docked/charging" status | DOCK = navigate to a CHARGER/PARK endpoint; output states `charging_verified:false` |
| KEEP_OUT not enforced on paths | Nav2 may plan through a keep-out polygon | Targets inside KEEP_OUT rejected; path crossing reported as warning; costmap Keepout Filter documented as follow-up |

## 12. Recommended implementation plan

1. Backend: route-plan snapshot (`mission.route_plan`, Flyway V65), planner with zone-rule resolution and
   validation, handlers dispatch from the snapshot, `speed_zones` + `return_to_start` payloads,
   WAIT 1..3600 s, DOCK handler, route-plan REST (`/api/missions/{id}/route-plan`,
   workflow route-preview), tests.
2. Robot: optional `return_to_start`, optional `speed_zones` with pose-based spatial enforcement in the
   Gateway lease loop (fail-safe to the most restrictive cap), WAIT 1..3600 s, schema copies kept identical,
   legacy ZIGZAG/WALL_FOLLOWING retired, tests.
3. Web: builder (WAIT units, DOCK, returnToStart, real route preview), mission route map (planned route,
   zones/rules, live pose, Nav2 plan, observed trajectory, progress), tests.
4. Mobile: route plan + progress list using the same API, tests.
5. Quality gates on all four repositories and reports.
