# HSMIBot — Emergency Response Phase 0  
## Updated Plan after Owner Decisions (2026-11-28)

**Gate:** Design only — **no code, no Flyway apply, no deploy** until you approve this revision.  
**Supersedes** conflicting Safe Point / defaults in `EMERGENCY_RESPONSE_PHASE0_AUDIT.md` §C.4, §E, §I.  
**AS-IS findings** in that audit remain valid; this document locks decisions and Phase 1–6 design.

---

## 0. Decision lock (§E / §I — confirmed)

| # | Decision |
|---|----------|
| 1 | Reuse `MissionStatus.PAUSED`; distinguish via `pauseReason` / emergency lock (no `PAUSED_EMERGENCY` unless later needed) |
| 2 | **Safe Point = `EndpointType.SAFE`** on existing `endpoint` table — **no** `map_safe_point` |
| 3 | No new priority/enabled columns; enable via `status=ACTIVE`; rank by path length then `endpoint_id` |
| 4 | Sync SAFE via **existing config sync**; robot caches locally; invalidate on `configuration_version` |
| 5 | Retreat on **ops/emergency channel**, not WORKFLOW step; exclusive motion vs WORKFLOW |
| 6 | Resolve FIRE: **OWNER only**; Backend enforces |
| 7 | Related OPEN fire: `robotId` + `houseId` (not correlation_key alone); do not ignore other-robot hazards on same map/path |
| 8 | No SAFE / retreat fail → stay PAUSED + checkpoint; no auto-cancel; resume from current pose after OWNER resolve if OK |
| 9 | Block teleop / voice move / new mission / normal resume during emergency; allow E-Stop + Cancel Mission |
| 10 | Approve `ComputePathToPose` client on Pi; path length primary; KEEP_OUT first, cone later |
| 11 | Gazebo: KEEP_OUT + 3 SAFE endpoints for selection/fallback/resume demo |
| 12 | Prefer **no new tables**; if checkpoint/session need new tables, present justification first |

---

## 1. EndpointType.SAFE — reuse design

### 1.1 Tables / columns reused (no new Safe Point table)

| Object | Reuse |
|--------|--------|
| Table `endpoint` | All geometry + identity |
| Columns | `endpoint_id`, `map_id`, `endpoint_key`, `endpoint_name`, `endpoint_type`, `position_x/y`, `orientation`, `frame_id`, `status`, `zone_id`, `zone_sequence_no`, timestamps |
| `status` | `ACTIVE` = eligible candidate; non-ACTIVE (e.g. deactivate path if exists) = excluded |
| `map.configuration_version` | Cache invalidation for robot |
| Config sync snapshot | Already lists **all** endpoints with `type`, `enabled` (`ACTIVE`) |

**Not added in P0:** `priority`, `enabled` columns, SafePoint entity, map↔safe mapping table.

### 1.2 Minimal migration (proposed V79 — **not applied until approve**)

```sql
-- Drop/recreate CHECK only; no new table.
ALTER TABLE endpoint DROP CONSTRAINT ck_endpoint_type_v32;
ALTER TABLE endpoint ADD CONSTRAINT ck_endpoint_type_v79
  CHECK (endpoint_type IN ('WAYPOINT', 'CHARGER', 'PARK', 'SAFE'));
```

Flyway head today: **V78**. No data loss.

### 1.3 Enum / contract surface to change

| Layer | File / artifact | Change |
|-------|-----------------|--------|
| Java enum | `mapping/entity/EndpointType.java` | Add `SAFE` |
| DTO OpenAPI | `MappingDtos.EndpointCreate/Write/View` | allowableValues include `SAFE` |
| Import | `MapImportParser` | Accept `SAFE` |
| Config OpenAPI | `ConfigurationSnapshot.Endpoint.type` | Allow `SAFE` |
| Config build | `ConfigurationDocuments` | No logic change (already emits type string) |
| Robot validate | `robot_agent/configuration.py` | Allow `SAFE` in type set |
| FE type | `mappingApi.ts` `EndpointType` | `'SAFE'` |
| FE UI | `RealisticMappingSidebar`, canvas markers | Option + distinct marker color/label |
| FE patrol | `zoneEndpointCandidates.ts` `STANDALONE_TYPES` | Add `SAFE` (like CHARGER/PARK) |
| FE dock filters | `DOCK_ENDPOINT_TYPES` | **Keep** CHARGER/PARK only |
| MQTT schema docs | mqtt-v2 / config schema if typed | Allow SAFE |

### 1.4 Queries that load endpoints **without** type filter (must harden)

| Location | Today | Required for SAFE |
|----------|--------|-------------------|
| `ZoneEndpointResolver.endpoints` | All ACTIVE in zone | **Exclude `SAFE`** (and keep CHARGER/PARK out of patrol if assigned) |
| `MappingService.setZoneEndpoints` | Accepts any endpoint IDs | **Reject** `SAFE` (and preferably CHARGER/PARK) with `ENDPOINT_TYPE_NOT_ASSIGNABLE_TO_ZONE` |
| `MissionRoutePlanner` PATROL_ZONE | Via zone resolver | Safe after resolver filter |
| `MissionRoutePlanner` MOVE_TO_POINT by key | Any ACTIVE | **Reject** `SAFE` as mission target (`SAFE_ENDPOINT_NOT_MISSION_TARGET`) |
| `WorkflowService` DOCK | CHARGER/PARK only | Unchanged |
| `NavigationObstacleRecoveryService` | CHARGER only | Unchanged |
| `ConfigurationDocuments.definition` | All endpoints | **Keep** SAFE in snapshot (robot needs them) |
| `MappingService.endpoints` list API | All types | OK (Studio shows SAFE) |
| FE `autoZoneEndpoints` / candidates | Excludes CHARGER/PARK | Add SAFE to standalone |
| Robot WorldModel | All enabled endpoints | Filter SAFE for patrol; use SAFE only in emergency selector |

### 1.5 API for managing SAFE endpoints

**Reuse existing mapping APIs** — no new Safe Point controller:

- `GET/POST /api/maps/{mapId}/endpoints`
- `GET/PUT/DELETE /api/maps/{mapId}/endpoints/{endpointId}`

Create/update with `endpointType: "SAFE"`. Same House OWNER rules as other endpoints.

Optional convenience (not required): `GET .../endpoints?type=SAFE` filter — only if list UX needs it; otherwise FE filters client-side.

### 1.6 Query pattern (BE → candidates)

```text
endpoints WHERE map_id = :activeMapId
  AND endpoint_type = 'SAFE'
  AND status = 'ACTIVE'
  AND frame_id = 'map'
ORDER BY endpoint_id ASC   -- deterministic tie-breaker
```

### 1.7 MQTT / robot cache for SAFE

| Mechanism | Behavior |
|-----------|----------|
| Config sync snapshot | Includes SAFE endpoints; `configVersion` / `configurationHash` |
| Robot | `configuration.py` accepts type SAFE; WorldModel stores them |
| Cache | On-disk / in-memory world model already tied to synced config — **no Postgres cache table** |
| Invalidate | New sync when `configuration_version` bumps after SAFE CRUD |
| Mission start | Prefer rely on synced config; optional: emergency pause payload may echo SAFE list + `configVersion` for assert |

No continuous Backend polling.

### 1.8 Regression rules for SAFE

- Patrol progress / route plan never includes SAFE.
- DOCK never selects SAFE.
- Zone auto-assign never picks SAFE.
- Existing WAYPOINT/CHARGER/PARK behavior unchanged.
- Config sync of map without SAFE still works.
- Robot rejects unknown types still rejects garbage; SAFE allowed.

---

## 2. Mission Checkpoint & Emergency Session — schema reuse analysis

### 2.1 What exists

| Store | Useful for? | Limitation |
|-------|-------------|------------|
| `mission.status` | `PAUSED` | No `pause_reason` column today |
| `mission.context_json` | Nested emergency + checkpoint blob | Written by step completion (`steps`); merge must preserve emergency; weak for SQL queries |
| `mission.execution_snapshot` | Workflow freeze at start | Wrong lifecycle for runtime emergency |
| `mission.route_plan` | Frozen patrol targets | Must **not** overwrite; checkpoint references plan seq/keys |
| `mission_step` | Between-step progress | **Insufficient** mid-`PATROL_ZONE` (one step, many legs) |
| `gateway_command` | Durable MQTT WORKFLOW outbox | Good pattern for durable emergency cmds if extended |
| Localization OPERATION requests | Ops channel pattern | **In-memory only** — **not** restart-safe (BR-31) |
| `alert` | OPEN/RESOLVED, robot, house | Resolve trigger; no session machine |
| Robot journal SQLite | Local command durability | Not BE source of truth for checkpoint |

### 2.2 Proposed approach — **no new tables in Phase 2 MVP** (for your review)

**A. Pause reason / emergency lock**

- Prefer **minimal column** (not a table):  
  `ALTER TABLE mission ADD COLUMN pause_reason varchar(32) NULL;`  
  Values e.g. `FIRE_EMERGENCY`, `null` when not paused.  
  *Rationale:* queryable, survives restart, avoids fighting `context_json` step merges.  
  If you reject any new column, nest `pauseReason` only under `context_json.emergency` (higher merge risk).

**B. Checkpoint + emergency session state**

Store under `mission.context_json` reserved object (preserve when updating `steps`):

```json
{
  "steps": { "...": "..." },
  "emergency": {
    "sessionId": "uuid",
    "phase": "WAITING_FOR_RESOLUTION",
    "alertId": 123,
    "triggeredAt": "...",
    "checkpointVersion": 1,
    "checkpoint": {
      "missionStepId": 456,
      "action": "PATROL_ZONE",
      "legIndex": 2,
      "nextWaypointKey": "P3",
      "completedWaypointKeys": ["P1","P2"],
      "dwellPhase": false,
      "returnToStart": false,
      "mapId": 10,
      "robotMapKey": "...",
      "configurationVersion": 8,
      "robotPoseAtPause": {"x":0,"y":0,"yaw":0},
      "pausedAt": "..."
    },
    "selectedSafeEndpointId": 99,
    "resumeBlockReason": null
  }
}
```

**C. Durable MQTT for pause / retreat / resume**

Do **not** use LocalizationService in-memory request map.  
Reuse **`gateway_command`** (or equivalent durable outbox) with new command kinds / ops envelope that still ACK/result like WORKFLOW — **without** advancing mission steps. Retreat results must not call patrol progress completion.

**D. When a new table WOULD be justified (escalate before coding)**

Only if review finds: concurrent `context_json` lost updates cannot be fixed with targeted JSON merge + version; or need multi-alert session history independent of one mission row. Then propose `mission_emergency_session` — **not** auto-created.

### 2.3 Mid-patrol resume (locked direction)

**R1 preferred:** Robot reports `legIndex` on emergency pause ACK → BE persists checkpoint → after resolve, ops `RESUME_MISSION` restores patrol from that leg (same mission, no progress reset). WORKFLOW batch must not treat pause as step `FAILED` that cancels remaining commands.

---

## 3. TO-BE workflow (aligned)

1. Valid FIRE alert (existing pipeline, alert-first).  
2. Idempotent emergency attach to running mission (or alert-only if no mission).  
3. Ops `EMERGENCY_PAUSE` → cancel Nav2 / freeze executor → ACK + leg snapshot.  
4. Persist checkpoint + `status=PAUSED` + `pause_reason=FIRE_EMERGENCY`.  
5. Robot selects among cached ACTIVE SAFE endpoints via ComputePathToPose + KEEP_OUT; rank path length then `endpoint_id`.  
6. Ops retreat NavigateToPose to SAFE — **no** mission progress update.  
7. Wait; OWNER `POST/PUT resolve` FIRE → after-commit resume gate (`houseId`+`robotId` OPEN fires, etc.).  
8. Ops resume → restore from checkpoint → delete/clear emergency checkpoint only after confirmed success.  

---

## 4. Implementation plan (revised)

### Phase 1 — EndpointType.SAFE management

| Item | Detail |
|------|--------|
| **Goal** | CRUD SAFE via existing Endpoint APIs + FE markers; sync to robot |
| **Repos** | BE-HSMIBot, FE-Web-HSMIBot, HSMIBot (config validate) |
| **Migration** | V79 CHECK only (above) — apply only after approve |
| **Add/change** | `EndpointType.SAFE`; DTO/OpenAPI; FE type + UI; robot type allowlist |
| **Filter sites** | ZoneEndpointResolver, setZoneEndpoints, MissionRoutePlanner MOVE_TO_POINT, FE STANDALONE_TYPES, WorldModel patrol consumers |
| **Reuse** | MappingService, EndpointRepository, ConfigurationDocuments, SlamStudio |
| **API** | Existing endpoint CRUD |
| **MQTT** | Config sync payload type SAFE |
| **Tests** | A01–A11 adapted to Endpoint SAFE; regression: patrol/dock/zone assign ignore SAFE |
| **Rollback** | Feature-hide FE option; constraint rollback only if no SAFE rows |
| **Risks** | SAFE accidentally assigned to zone if BE filter missed |

### Phase 2 — Emergency pause + checkpoint (no Safe Point table)

| Item | Detail |
|------|--------|
| **Goal** | Fire → pause mission, durable checkpoint, idempotent session |
| **Repos** | BE, Robot gateway, FE status |
| **Schema** | Prefer `pause_reason` column + `context_json.emergency` (**review before migrate**); no session table in MVP |
| **Change** | Unlock `MissionStateMachine` for PAUSED; implement pause path; cancel Nav2; ignore stale STEP_RESULT; LiveFire/AlertEngine hook (non-blocking) |
| **MQTT** | Ops/emergency pause + ACK (durable via gateway_command pattern) |
| **Tests** | B*, C* |
| **Risks** | PATROL_ZONE mid-leg; WORKFLOW batch coupling; context_json merge |
| **Rollback** | Feature flag disable fire→pause |

### Phase 3 — Selector + retreat

| Item | Detail |
|------|--------|
| **Goal** | ComputePathToPose rank SAFE; KEEP_OUT hard filter; retreat ops |
| **Repos** | Robot primary; BE session phase updates; FE status |
| **Add** | ComputePathToPose client; Emergency navigation coordinator; exclusive motion lock vs WORKFLOW/teleop |
| **Hazard** | KEEP_OUT first; cone later |
| **Tests** | D*, E* |
| **Risks** | KEEP_OUT not in Nav2 costmap — enforce in selector path check using synced polygons + planner path |
| **Rollback** | Pause-only mode |

### Phase 4 — OWNER resolve + auto-resume

| Item | Detail |
|------|--------|
| **Goal** | One-tap resolve → resume if preconditions met |
| **Repos** | BE AlertController resolve (FIRE, OWNER); FE replace local dismiss; Robot resume |
| **Gate** | OPEN fire by house+robot; checkpoint valid; localization; config version; path to next leg |
| **Checkpoint clear** | Only after resume success confirmed |
| **Tests** | F* |
| **Risks** | Duplicate resolve; resolve while retreating |

### Phase 5 — FE realtime

Emergency status strings (§17.2); SAFE markers; resolve UX waits STOMP; blocked reasons.

### Phase 6 — Gazebo + regression

- 5 patrol WPs; SAFE1 (KEEP_OUT / bad path), SAFE2 (shortest valid), SAFE3 (backup)  
- Inject fire; pause; checkpoint; select SAFE2; retreat; OWNER resolve; resume P3→P5  
- Failure scenarios; 5 core-flow regression; benchmarks  
- Test inject only in sim/test mode  

**Out of scope:** AI model/threshold, livestream, face recognition changes; prod push/migrate without approve.

---

## 5. MQTT motion exclusivity

| Rule | Enforcement |
|------|-------------|
| WORKFLOW nav active | Emergency pause cancels Nav2 + freezes mission executor |
| Emergency retreat active | WORKFLOW must not dispatch new goals; teleop motion blocked |
| Teleop | BE `TeleopService` + robot `full_ros.teleop` reject when emergency lock / PAUSED fire |
| E-Stop | Always allowed |
| Cancel Mission | Allowed per existing auth |
| New mission / normal resume API | Reject while emergency active / PAUSED with `FIRE_EMERGENCY` |

---

## 6. Resolve FIRE

- New BE endpoint e.g. `PUT /api/alerts/{id}/resolve`  
- Only if `category=FIRE_SAFETY` (or type FIRE_DETECTED), status OPEN/ACK  
- **OWNER** of house only  
- Sets `status=RESOLVED`, `resolvedAt`, `resolvedBy` if columns exist  
- After-commit: try resume orchestration (idempotent)  
- FE: replace local-only resolve  

---

## 7. Still open for your review (before Phase 1 code)

1. **Approve V79** CHECK-only migration text above?  
2. **Approve `mission.pause_reason` column** (recommended) vs only `context_json`?  
3. Confirm **reject SAFE** as MOVE_TO_POINT / zone member (recommended yes).  
4. Confirm durable emergency MQTT via **`gateway_command` extension** vs new outbox table (prefer extend).  
5. Approve **R1** mid-patrol resume from `legIndex`.  

---

## 8. Explicit non-actions until you approve this plan

- No source edits  
- No Flyway apply on any environment  
- No AI / livestream / face changes  
- No production deploy / push  

**Awaiting approval of this updated plan to start Phase 1 (SAFE endpoint only).**
