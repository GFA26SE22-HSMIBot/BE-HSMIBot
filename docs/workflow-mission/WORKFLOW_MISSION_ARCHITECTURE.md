# Workflow & Mission Target Architecture

Companion documents: `WORKFLOW_MISSION_AUDIT.md` (current state), `WORKFLOW_MISSION_API_CONTRACT.md`
(wire formats), `WORKFLOW_MISSION_IMPLEMENTATION_REPORT.md`, `WORKFLOW_MISSION_TEST_REPORT.md`.

## 1. Responsibilities

```
FE defines ──► Backend orchestrates ──► Robot executes ──► Backend records ──► FE monitors
```

| Layer | Owns | Never does |
|---|---|---|
| FE-Web / Mobile | Authoring Workflows (Web), creating/starting/cancelling Missions, visualizing plan, progress and live state | Resolving zones, inventing coordinates, fabricating progress or velocity |
| Backend | Workflow versions, validation, Mission lifecycle, **Mission Route Plan** (zone→endpoint resolution, ordering, zone rules), branching (CHECK_IF), dispatch, results, history, realtime | Driving motors, path planning |
| Robot (FULL Gateway + Nav2) | Executing ordered, already-resolved targets; enforcing the speed constraints it was given; safety (lease, watchdog, collision monitor) | Holding Workflow templates, Zone business entities, branching, resolving Zone→Endpoint |

**Workflow** = reusable, versioned template (DRAFT/ACTIVE/INACTIVE/ARCHIVED). **Mission** = one
execution of an ACTIVE workflow version on one Robot, with an immutable snapshot of the definition
(`mission_step.input_data`, `mission.execution_snapshot`) and – new – of the resolved route
(`mission.route_plan`).

## 2. Multi-Zone Route Planning

Three distinct artifacts:

| Artifact | Where | Meaning |
|---|---|---|
| **Workflow Plan** | Workflow version (steps + static config) | What the author asked for: `PATROL_ZONE(A) → PATROL_ZONE(B) → DOCK(D)` |
| **Mission Route Plan** | `mission.route_plan` (jsonb, frozen at Mission start) | Ordered targets resolved from the Workflow Plan on the Mission's map: `A1 A2 A3 A4 B1 B2 B3 D` |
| **Actual Trajectory** | Telemetry: stored pose history (sparse, one sample per `app.robot.mqtt.telemetry-history-seconds`) + the live Nav2 plan | Where the Robot really went; Nav2 chooses the path between targets. Never derived from the plan |

Planner (`mission/route/MissionRoutePlanner`):

1. Walk the enabled steps in execution order (Task sequence, then Step sequence).
2. `MOVE_TO_POINT` → one target (endpoint, or the Direct-Goal map target).
3. `PATROL_ZONE` → the zone's ACTIVE endpoints in `zone_sequence_no` order (`ZoneEndpointResolver`);
   plus one return target to the first endpoint only when `returnToStart=true` (default **false**).
4. `DOCK` → one target (CHARGER or PARK endpoint).
5. Concatenate across steps preserving order. An endpoint belongs to at most one zone, so multi-zone
   patrols never repeat an endpoint; an endpoint explicitly targeted twice by the author yields a
   `DUPLICATE_ENDPOINT_VISIT` warning, never a silent removal.
6. Steps after the first `CHECK_IF` are marked `conditional` (they may be SKIPPED by branching).

Rejections (Mission start fails with 409 and nothing is sent): zone missing/inactive, zone without
active endpoints (`PATROL_ZONE_NO_ENDPOINTS`), more than 16 endpoints, endpoint missing/inactive,
non-`map` frame, target outside the map, target inside KEEP_OUT (see the exemption below), a stop
inside NO_STOP (see §6), DOCK target not CHARGER/PARK, speed-zone payload too large. "Inside" means
within footprint radius + localization tolerance (0.20 + 0.10 m) of the polygon.

**KEEP_OUT grouping exemption (decision to confirm).** Existing data uses Zones of type KEEP_OUT (the
Mapping Studio default type) as patrol groups whose endpoints lie inside them. Rejecting those would
break every existing patrol. The planner therefore accepts a target inside a KEEP_OUT zone **only when
the endpoint is assigned to that same zone**, and reports `KEEP_OUT_ZONE_HAS_ASSIGNED_ENDPOINT` as a
warning; such a zone is treated as a grouping zone (not a keep-out) for segment warnings as well. Any
other target inside KEEP_OUT is `TARGET_IN_KEEP_OUT`. A clean model needs a separate zone type (or flag)
for patrol groups; this is a data-model change left for the team to decide. Path feasibility between targets is
**not** computed by the Backend (no planner there); the Robot re-checks every target against its map
(FREE cell) at admission and Nav2 plans each leg.

Progress is tracked per step (authoritative step status) and per target:

- `REACHED` from the authoritative result (`MOVE_TO_POINT`/`DOCK` success, PATROL `stops[]`).
- For a running patrol, the current target is derived from the latest fresh telemetry Nav2 plan goal
  matched to a target of that step (≤0.30 m); earlier targets of that step are `REACHED` with source
  `ORDER_INFERRED`. The source of every derived status is reported; nothing is fabricated.

## 3. Zone Rule Model

Zone types map to navigation rules (one type per zone in the current data model; the rule list is a
list so more rule kinds can be added without changing the plan schema):

| Zone type | Rule | Parameters |
|---|---|---|
| `SPEED` | `SPEED_LIMIT` | `maxLinearVelocity = min(0.15, zone.speedLimit if set)`, `maxAngularVelocity = 0.65` (not below the Robot ceiling) |
| `NO_STOP` | `NO_STOP` | – |
| `KEEP_OUT` (and legacy `null`) | `KEEP_OUT` | – |
| outside every zone | normal | `maxLinearVelocity 0.20`, `maxAngularVelocity 0.70` |

Values are configurable (`app.navigation.policy.*`) and are **maxima**, never targets.

## 4. Rule Precedence

Deterministic, applied wherever several rules affect the robot (zones currently cannot overlap –
`MapGeometry.disjointInteriors` – but the footprint margin can touch two adjacent zones):

1. Safety stops (collision monitor, watchdog, lease loss, emergency) always win.
2. `KEEP_OUT`: targets inside are rejected.
3. Speed: the **lowest** applicable linear and angular limit wins (`min`), including the step's own `maxSpeed`.
4. `NO_STOP` is never relaxed by any other rule; it only constrains planned stops.

## 5. Navigation Policy Enforcement

**Speed limits** – Backend sends the SPEED polygons with each navigation command as optional
`speed_zones` (only when such zones exist). The Gateway evaluates them every lease tick (20 Hz)
against the localized pose (`map → base_footprint`), inflated by footprint radius 0.20 m + localization
tolerance 0.10 m, with 0.10 m exit hysteresis, and publishes the effective limit on `/full/speed_limit`
(`nav2_msgs/SpeedLimit`, absolute). This works mid-segment, independent of waypoints. Without a fresh
pose the most restrictive zone limit applies (fail-safe). Nav2 DWB scales `max_vel_theta` with the
same ratio (`0.65 × 0.15/0.20 ≈ 0.49 rad/s`), and the static ceilings (DWB 0.65 rad/s, behavior_server
spin 0.65 rad/s, raised 30% from 0.5 for in-place turns) are already ≤ 0.65/0.70 rad/s; the Gateway refuses any zone whose angular limit is
below its static ceiling instead of pretending to enforce it.

Nav2 alternatives evaluated: Costmap **Speed Filter** (needs a filter-mask map server and a mask
synchronized with zone edits – heavier, and loses per-Mission snapshot semantics); **Keepout Filter**
(recommended follow-up for path-level KEEP_OUT, see §9); controller limits alone (static, not
spatial); velocity smoother (static ceiling only). The `SpeedLimit` topic was already wired in FULL
(`navigation_base.launch.py` remap, adapter publisher), so the chosen design adds no new ROS node.

**Polygon budget** – every COMMAND must fit 4096 bytes. Each polygon is reduced to ≤ 8 vertices by
convex hull, then minimum-area rectangle if still larger (always a superset: never weaker), at most
8 SPEED zones per command; otherwise Mission start is rejected (`SPEED_POLICY_TOO_COMPLEX`).

## 6. No-Stop Semantics

The Robot comes to rest at every navigation target (Nav2 goal end), dwells at every patrol stop
(sensing + person check) and stands still during WAIT and sensing/audio/capture steps, all of which
happen at the previous target. Therefore:

- Any navigation target (MOVE_TO_POINT, PATROL waypoint, patrol return, DOCK) whose footprint
  (radius + tolerance) intersects a NO_STOP polygon is rejected (`NO_STOP_TARGET`). Pass-through
  endpoints are not supported by the runtime, so they are not offered.
- A stationary step before the first navigation runs at the Robot's start position: rejected when the
  fresh live pose is inside NO_STOP (`NO_STOP_DWELL_AT_START`) or when NO_STOP zones exist and no fresh
  pose is available (`NO_STOP_START_POSITION_UNKNOWN`).
- Crossing a NO_STOP zone while moving is allowed; safety stops inside it remain allowed.

## 7. Route Visualization

Web Mission monitor and Workflow preview render, on the real map image:

- planned route (ordered targets, straight-line connectors labelled as order, not path),
- zones with rule styling (SPEED amber, NO_STOP purple, KEEP_OUT red) and limits,
- live robot pose, Nav2 active plan, recorded positions from the Backend telemetry history (sparse samples, labelled as such),
- completed / current / upcoming targets with the source of each status,
- the active rules at the current pose and the effective speed ceiling (computed by the Backend from the
  frozen plan polygons and the live pose, labelled as derived),
- velocity is shown as “not reported” – telemetry carries no velocity.

Mobile shows the ordered target list with progress and active rule (same API).

## 8. Mission Plan Snapshot and Versioning

- The route plan is built and validated in `MissionExecutionService.run()` (before RUNNING) and stored
  in `mission.route_plan` (Flyway V65) with `planId` (UUID), `planVersion 1`, `schemaVersion 1`.
  It is built only when the Mission has at least one navigation step (MOVE_TO_POINT, PATROL_ZONE, DOCK).
- Navigation handlers dispatch from the snapshot; editing Zones/Endpoints/rules later never changes a
  running Mission's coordinates or limits. Map identity is still re-checked per batch (`ActiveMaps.forMission`).
- Fail-closed on deletion: if an endpoint of the snapshot was deleted or deactivated after the Mission
  started, the step that would drive to it fails with `WORKFLOW_ENDPOINT_NOT_FOUND` instead of driving
  to a point the owner removed.
- WORKFLOW batches are additionally split at 32 commands or ~30 000 bytes so a long multi-zone Mission
  never exceeds the Robot's message limits.
- Missions created before V65 have no plan; handlers fall back to the previous live resolution.
- A Workflow route **preview** (`GET .../workflows/{id}/route-preview`) uses the same planner on the
  workflow's map without persisting anything.

## 9. Step semantics

| Step | Executor | Semantics |
|---|---|---|
| MOVE_TO_POINT | Robot | Backend resolves endpoint → pose (+ `speed_zones`). Direct Goals (map-click navigation) also carry `speed_zones` |
| PATROL_ZONE | Robot | Backend resolves zone → ordered waypoints; Robot never sees the zone id; `return_to_start` optional (Robot default true for backward compatibility, Backend sends false unless configured) |
| DOCK | Robot (MOVE_TO_POINT wire action) | Navigate to a CHARGER/PARK endpoint. No docking action server or charge-contact feedback exists, so the result says `charging_verified:false` |
| WAIT | Robot (Gateway-local timer, no motor lease) | `durationSeconds` 1..3600; the Robot's queued steps wait locally, cancellation stops it immediately |
| CHECK_IF | Backend | Operators EQ NE GT GTE LT LTE IN NOT_IN on step outputs; no expressions |

Known limitations: KEEP_OUT is enforced on targets, not on Nav2 paths (segments that may cross one only
produce `SEGMENT_MAY_CROSS_KEEP_OUT` warnings; Keepout Filter follow-up); a Mission made only of
stationary steps (WAIT, sensing, audio) has no route plan, so NO_STOP is not checked for it;
Robot WAIT/`return_to_start`/`speed_zones` require deploying the Robot change **before** the Backend.

## 10. Compatibility and rollout

All wire changes are additive or relaxations: `return_to_start`, `speed_zones` optional;
WAIT `duration_seconds` range 1..3600 (1 unchanged). An old Robot rejects the new keys/values with a
schema/parameter error (fail-closed, no motion). Deployment order: Robot → Backend → FE.

`app.navigation.policy.enforce-speed-zones` (default `true`) lets the Backend be deployed before a Robot
that understands `speed_zones`: with `false` no `speed_zones` are sent and SPEED rules are reported with
enforcement `DISABLED` in the plan (the UI shows them as not enforced), never as enforced.
