# Workflow & Mission API Contract (route plan extension)

Scope: the REST and MQTT changes made for multi-zone route planning, zone rules, WAIT and DOCK.
Unchanged contracts (Mission CRUD/start/cancel/execution, other step actions, telemetry) are not
repeated. Field names are exactly what the code serializes.

## 1. REST

### 1.1 `GET /api/missions/{missionId}/route-plan`

`operationId getMissionRoutePlan`. Bearer auth; caller needs the HISTORY permission in the Mission's
House. Read-only, never contacts the Robot. Envelope `{"data": MissionRouteView}`.

| Field | Type | Meaning |
|---|---|---|
| `missionId`, `missionStatus` | number, string | |
| `plan` | `MissionRoutePlan` or `null` | `null` when the Mission has no navigation step or started before V65 |
| `progress` | object or `null` | `null` when `plan` is `null` |
| `progress.currentTargetSeq` | number or `null` | the single in-flight target, if any |
| `progress.steps[]` | `{missionStepId, workflowStepId, action, status, startedAt, completedAt}` | authoritative step status |
| `progress.targets[]` | `{seq, status, source}` | `status` ∈ PENDING, ACTIVE, REACHED, FAILED, NOT_COMPLETED, CANCELLED, SKIPPED; `source` ∈ STEP_RESULT, STEP_STATUS, TELEMETRY_PLAN_GOAL, ORDER_INFERRED, NONE |
| `live` | object or `null` | only while the Mission executes and the Robot is online with a pose |
| `live.pose` | `{frameId, x, y, yaw, ageMs}` | telemetry pose |
| `live.navigationPlan` | `{frameId, ageMs, points[{x,y}]}` or `null` | current Nav2 global path from telemetry |
| `live.activePolicyIds[]` | string | plan policies whose polygon is within footprint + tolerance of the pose |
| `live.effectiveMaxLinearVelocity`, `live.effectiveMaxAngularVelocity` | number | ceiling derived from plan + pose (min rule); **not** a measured speed |
| `live.velocityReported` | `false` | telemetry carries no velocity |
| `observedTrajectory` | `{sampleIntervalSeconds, points[[x,y]]}` | stored telemetry poses between Mission start and end (≤500), sparse |

Progress rules (no guessing): a target is REACHED from a successful step result (MOVE_TO_POINT/DOCK) or
from the PATROL `stops[]` output; in a running patrol the active target is the one matching the live Nav2
plan goal within 0.30 m, earlier targets of that step are REACHED with source `ORDER_INFERRED`; only the
first in-flight step (DISPATCHED/RUNNING/RECONCILING) can be ACTIVE; everything without evidence stays PENDING.

### 1.2 `GET /api/houses/{houseId}/workflows/{workflowId}/route-preview`

`operationId previewWorkflowRoute`. Bearer auth, Workflow read access. Persists nothing. Envelope
`{"data": {workflowId, valid, plan, issues[]}}`. Uses the Workflow's map, or the House's Active Map when
the Workflow has none; without a READY map: `valid:false`, `plan:null`,
`issues:[{code:"WORKFLOW_MAP_NOT_FOUND"}]`. The Robot position is unknown in a preview, so
`NO_STOP_START_POSITION_UNKNOWN` is a warning here and is re-checked with the live pose at Mission start.

### 1.3 `MissionRoutePlan` (schema 1)

```json
{
  "schemaVersion": 1, "planId": "uuid", "planVersion": 1,
  "missionId": 7, "workflowId": 3, "mapId": 5, "mapName": "home",
  "createdAt": "2026-11-13T04:00:00Z",
  "snapshotPolicy": "FROZEN_AT_MISSION_START | PREVIEW",
  "navigationDefaults": { "maxLinearVelocity": 0.2, "maxAngularVelocity": 0.7 },
  "geometry": { "footprintRadius": 0.2, "localizationTolerance": 0.1 },
  "policies": [{
    "policyId": "zone-9", "zoneId": 9, "zoneKey": "ZONE_0009", "zoneName": "Hall",
    "ruleType": "SPEED_LIMIT | NO_STOP | KEEP_OUT",
    "maxLinearVelocity": 0.15, "maxAngularVelocity": 0.6,
    "polygon": [[0,0],[0,1],[1,1],[1,0]],
    "enforcedPolygon": [[0,0],[0,1],[1,1],[1,0]],
    "enforcement": "ROBOT_SPEED_ZONE | PLAN_VALIDATION | DISABLED"
  }],
  "steps": [{
    "missionStepId": 11, "workflowStepId": 21, "name": "Patrol A", "action": "PATROL_ZONE",
    "zoneId": 1, "zoneKey": "ZONE_A", "returnToStart": false, "targetSeqs": [1,2,3,4], "conditional": false
  }],
  "targets": [{
    "seq": 1, "missionStepId": 11, "workflowStepId": 21, "action": "PATROL_ZONE",
    "kind": "ENDPOINT | MAP_TARGET | PATROL_ENDPOINT | PATROL_RETURN | DOCK", "indexInStep": 0,
    "endpointId": 31, "endpointKey": "EP_A1", "endpointName": "A1", "endpointType": "PATROL",
    "zoneId": 1, "x": 1.0, "y": 2.0, "yaw": 0.0, "policyIds": ["zone-9"], "conditional": false
  }],
  "segments": [{ "fromSeq": null, "toSeq": 1, "crossesPolicyIds": [], "approximation": "STRAIGHT_LINE" }],
  "warnings": [{ "code": "DUPLICATE_ENDPOINT_VISIT", "message": "…", "workflowStepId": 21, "targetSeq": 5 }]
}
```

- Zone ids/keys appear only in this REST view for display; they never go to the Robot.
- `segments` are straight lines between consecutive targets (`fromSeq:null` = from the Robot's start
  position, not drawn). They are an approximation for warnings and display, not the Nav2 path.
- `enforcedPolygon` is what the Robot receives for SPEED rules (convex, ≤ 8 vertices, a superset of `polygon`).
- `conditional:true` marks steps/targets after a CHECK_IF: they may be SKIPPED.

### 1.4 Issue codes

Blocking (Mission start → HTTP 409 with the first code; message lists up to 5 issues; preview → `valid:false`):

| Code | Cause |
|---|---|
| `WORKFLOW_ENDPOINT_NOT_FOUND` | endpoint missing/inactive on the Mission map; also at dispatch when a frozen endpoint was deleted/deactivated after start |
| `WORKFLOW_ZONE_NOT_FOUND` | zoneKey missing or zone not ACTIVE on the map |
| `PATROL_ZONE_NO_ENDPOINTS` / `PATROL_ZONE_TOO_MANY_ENDPOINTS` | zone has 0 / more than 16 active endpoints |
| `NAVIGATION_FRAME_UNSUPPORTED` | endpoint not in frame `map` |
| `MAP_MISMATCH` | Direct-Goal target on another map |
| `DOCK_ENDPOINT_TYPE_INVALID` | DOCK endpoint is not CHARGER/PARK |
| `NO_STOP_TARGET` | a target (incl. patrol stop, return, dock) within 0.30 m of a NO_STOP zone |
| `NO_STOP_DWELL` | a stationary step (WAIT, sensing, audio…) runs at a target inside NO_STOP |
| `NO_STOP_DWELL_AT_START` | a stationary step before the first navigation, Robot currently inside NO_STOP |
| `NO_STOP_START_POSITION_UNKNOWN` | same, NO_STOP zones exist and no fresh (≤ 5 s) map pose (warning in preview) |
| `TARGET_IN_KEEP_OUT` | target within 0.30 m of a KEEP_OUT zone it is not assigned to |
| `KEEP_OUT_ZONE_HAS_ASSIGNED_ENDPOINT` | target within 0.30 m of a KEEP_OUT zone it is assigned to |
| `SPEED_POLICY_TOO_COMPLEX` | more than 8 SPEED zones on the map |
| `ZONE_POLYGON_INVALID` | stored zone polygon cannot be parsed |
| `NAVIGATION_PAYLOAD_TOO_LARGE` | a navigation COMMAND input would exceed 3800 bytes (raised at dispatch) |

Warnings (never block): `DUPLICATE_ENDPOINT_VISIT`, `SEGMENT_MAY_CROSS_KEEP_OUT`, `NO_STOP_START_POSITION_UNKNOWN` (preview only).

## 2. Workflow `staticConfig` (FE → Backend)

| Action | Keys | Rules |
|---|---|---|
| WAIT | `durationSeconds` (or legacy `duration_seconds`, never both) | integer 1..3600; `retryCount 0` |
| PATROL_ZONE | `zoneKey`, `maxSpeed`, `sensors`, **`returnToStart`** | `returnToStart` optional boolean, default `false` |
| DOCK | `dockEndpointKey`, `maxSpeed` | endpoint ACTIVE and type CHARGER or PARK; `timeoutSeconds` 1..600 (default 600) |
| MOVE_TO_POINT | unchanged | |

The step-type catalog (`GET /api/step-types`) now lists DOCK as executable with fields
`dockEndpointKey`, `maxSpeed`; PATROL_ZONE with `returnToStart`; WAIT with `duration_seconds` 1..3600.

DOCK step result stored by the Backend: `{"action":"DOCK","endpointKey":"…","arrived":true,"charging_verified":false}`.

## 3. MQTT v2 (Backend ↔ Robot)

Schema copies byte-identical in all three locations, sha256
`c86c6698fd7151f350c52c61b1b909d4c94f8ffa51d1a293954518f0f3570949`.

| Change | Direction | Compatibility |
|---|---|---|
| WAIT `input.duration_seconds` 1..3600 (was const 1); success output must echo the same value | BE → Robot, Robot → BE | `1` unchanged; old Robot rejects N > 1 (fail-closed) |
| MOVE_TO_POINT / PATROL_ZONE optional `speed_zones[1..8]` of `{max_speed (0,0.2], max_angular [0.65,0.8], polygon[3..8 of [x,y]]}` | BE → Robot | sent only when the plan has enforced SPEED rules; old Robot rejects the unknown key (fail-closed) |
| PATROL_ZONE optional `return_to_start` boolean (Robot default `true`, Backend sends `false` unless configured) | BE → Robot | additive |
| DOCK is sent as `action:"MOVE_TO_POINT"` to the DOCK endpoint pose | BE → Robot | no new Robot action |
| WORKFLOW batches split at 32 commands or 30 000 bytes, and before every CHECK_IF | BE → Robot | within existing limits |

Robot behaviour for `speed_zones`: evaluated every lease tick against the localized pose, polygon inflated by
0.30 m, exit hysteresis 0.10 m, effective limit `min(max_speed, zone limits)` published on `/full/speed_limit`;
without a fresh pose all zones apply; angular limits below the static 0.65 rad/s ceiling are refused
(`SPEED_ZONE_ANGULAR_UNENFORCEABLE`); a limit that cannot be published stops the step (`SPEED_LIMIT_NOT_APPLIED`).

## 4. Contract matrix

| Concept | FE-Web | FE-Mobile | Backend | Robot |
|---|---|---|---|---|
| WAIT duration | editor 1..3600 s (sec/min units), `durationSeconds` | displays config | validates 1..3600, sends `duration_seconds`, checks echo | waits N s, cancellable, no motor lease |
| PATROL order across zones | shows plan order | lists plan order | resolves zones → ordered endpoints, freezes plan | drives given waypoints in order |
| `returnToStart` | checkbox (default off) | shown in plan | `return_to_start` | default true when absent |
| DOCK | CHARGER/PARK endpoints only, "charging not verified" | shown in plan | DockHandler, output `charging_verified:false` | MOVE_TO_POINT |
| SPEED_LIMIT | zone overlay, active rule, derived ceiling | rule text | policy + `speed_zones` | spatial cap on `/full/speed_limit` |
| NO_STOP | overlay, issues | issues | rejects stops inside at start | — (never receives zones) |
| KEEP_OUT | overlay, segment warnings | issues | rejects targets inside (grouping exemption) | map FREE-cell admission check only |
| Progress | per target with source | per step/target | route-plan view | STEP_RESULT, telemetry plan |
| Velocity | "not reported" | "not reported" | `velocityReported:false` | not in telemetry |
