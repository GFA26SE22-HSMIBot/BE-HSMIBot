# HSMIBot — Emergency Response & Mission Recovery  
## Phase 0: Audit & Design (AS-IS / Gap / TO-BE / Plan)

**Date:** 2026-11-28  
**Gate:** Design only — **no source edits, no Flyway, no deploy, no AI threshold changes.**  
**Flyway head (prod):** V78. Next migration if approved: **V79+**.

> **Owner decisions locked 2026-11-28:** Safe Point = `EndpointType.SAFE` (no `map_safe_point`).  
> Authoritative updated plan: [`EMERGENCY_RESPONSE_PHASE0_UPDATED_PLAN.md`](./EMERGENCY_RESPONSE_PHASE0_UPDATED_PLAN.md).  
> Sections §C.4 / §E / §I below are **superseded** by that document.

---

## A. AS-IS Analysis

### A.1 Architecture (relevant slice)

```
Camera MJPEG → AI-service (VPS, YOLOv8n fire)
  → LiveFire ingest (BE)
  → Alert Engine / LiveFireIngestService
  → Alert OPEN + notification + JPEG/MP4 evidence (async)
  → FE Incidents / Notifications (STOMP + REST)

Workflow Definition → Mission start
  → MissionExecutionService advances MissionStep
  → MQTT WORKFLOW / STEP commands
  → Robot Gateway (full_ros / nav2 NavigateToPose)
  → STEP_RESULT → BE completes step → next step
```

### A.2 Mission execution (source-backed)

| Topic | Finding | Evidence |
|-------|---------|----------|
| Statuses | `QUEUED, RUNNING, PAUSED, CANCEL_REQUESTED, RECONCILING, COMPLETED, FAILED, CANCELLED` | `MissionStatus.java` |
| Executing set | `RUNNING, PAUSED, CANCEL_REQUESTED, RECONCILING` | `MissionExecutionService.EXECUTING` |
| **Pause/Resume** | **Not implemented.** `unsupportedControl` → `409 MISSION_PAUSE_UNSUPPORTED`. `MissionStateMachine` also rejects transitions **to** `PAUSED`. Resume API stub incorrectly targets `PAUSED` (not RUNNING). | `MissionExecutionService`, `MissionStateMachine`, `MissionController` |
| Cancel | End-to-end: BE `cancelOutstanding` → MQTT CANCEL → robot journal tombstone + Nav2 stop; remaining WORKFLOW batch fails `CANCELED_BY_BACKEND` | `cancelLocked`, `full_engine.cancel` |
| Progress (between steps) | Durable: `mission_step.status` + `context_json` + frozen `route_plan` | `MissionExecutionService.complete` |
| Progress (mid-patrol) | **`PATROL_ZONE` = one MissionStep** with many `waypoints[]`. Per-leg progress is **ephemeral** (`MissionRouteService` telemetry inference / terminal `stops[]` only). **Not durable mid-leg.** | `PatrolZoneHandler`, `full_ros.Patrol`, `MissionRouteService` |
| Checkpoint | **No** BE checkpoint / leg index. Robot journal is local SQLite only. `MissionStep.actual_position_*` columns exist but **unwritten**. | schema / entities |
| Concurrent nav | Teleop blocked while `MOTION_OWNED`; robot rejects teleop if nav active; STOP can cancel active step | `TeleopService`, `full_ros.teleop` |
| Restart | BE resends WORKFLOW; robot may `GATEWAY_RESTART_EXECUTION_UNCERTAIN` / fault latch; expiry → `RECONCILING` (no auto-resume) | `MqttOutbox`, `full_engine`, `expire` |

### A.3 Fire detection & alerts

| Topic | Finding | Evidence |
|-------|---------|----------|
| Pipeline | AI fire → `LiveFireIngestService` → Alert create/correlate | BE fire/live + Alert Engine |
| Dedup / correlate | OPEN/ACK fire per robot window; episode ≠ incident | Recent fire correlation fix; `findOpenFireForRobot` |
| Evidence | JPEG-first + MP4 async; alert not blocked on upload | Live fire ingest |
| Intrusion | Separate path; continues patrol — **no mission pause today** | Live recognition ingest |
| Alert statuses | Create as **OPEN**. `RESOLVED` only via env auto-resolve. **`ACKNOWLEDGED` never written** (`acknowledged_at` unused). | `Alert.java`, `AlertDistributionService` |
| Correlate | `correlateIntoOpenFire` first (robot + FIRE_DETECTED + OPEN/ACK + ~PT10M); then AlertEngine; cooldown still attaches evidence | `LiveFireIngestService` |
| Env auto-resolve | Skips `FIRE_SAFETY` / `INTRUSION` and fused AI/smoke/temp | `resolveEnvironmentAlert` |
| AI episode `RESOLVED` | Camera quiet → STOMP `observationEnded`; **does not** close alert | `updateLifecycle` |
| **User resolve FIRE** | **No** resolve/ack REST — only read/unread on `AlertRecipient` | `AlertController` |
| FE “resolve” | Local `resolved` + `markAlertRead`; badge treats `readAt` as resolved | `AppLayout.tsx` |
| Fire → mission | **None.** Dispatch UI only navigates to mission list. Seed fire steps are in-mission only. | `AppLayout`, V44 workflows |

### A.4 Map / points / Nav2 / MQTT

| Topic | Finding | Evidence |
|-------|---------|----------|
| Endpoint types | `WAYPOINT`, `CHARGER`, `PARK` — **no SAFE** (V32 CHECK) | `EndpointType.java` |
| Zone types | `KEEP_OUT`, `SPEED`, `NO_STOP` | `ZoneType.java` |
| Config sync | Snapshot only `zones` + `endpoints` with those types — robot `configuration.py` rejects unknown endpoint types | `ConfigurationSyncService`, `configuration.py` |
| Safe Point | **Does not exist** as entity/type | — |
| Nav2 action | FULL stack: **`/full/navigate_to_pose`** (`NavigateToPose`) | `full_navigation.py`, launch remaps |
| ComputePathToPose | Inside Nav2 BT (`navigate_to_pose_no_wait.xml`); **no** Python ActionClient for plan-only | `nav2_navigation.py` |
| KEEP_OUT | Enforced on **BE planner/admission** only — **not** injected into Nav2 costmap | `MissionRoutePlanner`, FE-BE-ROBOT-CONTRACT |
| Pose history | In-memory ring; fire uses pose-at-`observedAt` + zone polygon — **no camera bearing** | `PoseHistoryService`, `ZoneResolverService` |
| RGB-D | Aurora depth health only; fire = RGB MJPEG → VPS YOLO | bringup / `LiveFireIngestService` |
| FE placement | `SAFE_CLEARANCE_M` (0.2 m) occupancy validators reusable | `mapOccupancy.ts` |

### A.5 Frontend hooks

- Map Studio: endpoints/zones editing — reusable for Safe Point markers.
- Incidents page: alert cards/evidence/realtime — needs real resolve + emergency status panel.
- Notifications drawer: “Bỏ qua” / local resolved — **not** suitable as “Đã xử lý sự cố” for resume.
- Mission UI: route/progress APIs exist; no PAUSED_EMERGENCY UX.

### A.6 Reusable building blocks

1. Mission step progress as source of truth (extend, don’t invent parallel progress).
2. MQTT cancel + Nav2 cancel_goal for emergency stop of current goal.
3. Alert Engine fire correlation / OPEN fire query for trigger + “related OPEN fires” gate.
4. KEEP_OUT zones as known-hazard polygons (partial).
5. Endpoint CRUD + map canvas pickers for Safe Point UI pattern.
6. STOMP house realtime for status relay.
7. Direct Goal / localization ops channel patterns for new emergency commands (or extend WORKFLOW carefully).
8. PoseHistoryService (expand TTL/capacity if used for hazard timestamp).

---

## B. Gap Analysis

| Gap | Impact | Severity |
|-----|--------|----------|
| No mission pause/resume (+ state machine forbids `PAUSED`) | Cannot freeze patrol mid-fire | **Blocker** |
| **`PATROL_ZONE` is one step** — no durable leg index | Spec “resume at P3” needs **new** mid-patrol checkpoint contract (BE + robot) | **Blocker / design pivot** |
| WORKFLOW batch: one fail cancels remaining steps | Pause must not look like step failure or rest of batch dies | **High** |
| No Safe Point model | Nowhere to retreat | **Blocker** |
| No plan-only ComputePathToPose client | Cannot rank path length without adding ActionClient | **High** |
| KEEP_OUT not in Nav2 costmap | Retreat path can physically cross keepout unless robot/filter added | **High** |
| No emergency session / fire→mission bridge | Duplicate pause risk; alerts are notify-only | **High** |
| No durable FIRE resolve API | Cannot drive auto-resume; FE dismiss leaves alert OPEN → correlate continues | **Blocker** |
| Hazard bearing P0 missing | Only pose+zone; BR-15 may force stay-in-place often | **High** |
| Dual Nav2 goals / teleop ownership | Need exclusive emergency coordinator | **High** |
| Restart / RECONCILING | No resume from RECONCILING; journal uncertain mid-nav | **High** |

**Design note (checkpoint):** Reusing only `mission_step.status` is **insufficient** for mid-`PATROL_ZONE` resume. Checkpoint must capture at least: `missionId`, `missionStepId` (PATROL_ZONE), `legIndex` / next waypoint key, completed legs, dwell phase, loop/`return_to_start` flags, map/config versions — sourced from robot patrol state at pause ACK, then persisted on BE before retreat.

**Still need confirmation:**

1. Safe Point storage: extend `EndpointType` + config sync **vs** new table (see §E).
2. Retreat transport: dedicated emergency command vs `MOVE_TO_POINT` outside mission WORKFLOW.
3. Clock sync VPS↔Pi for capture timestamp.
4. Whether mid-patrol resume is in MVP or “cancel PATROL_ZONE + re-dispatch remaining legs as new steps” is acceptable.

---

## C. TO-BE Design (proposed; pending approval)

### C.0 Diagrams

#### Sequence — Fire → Pause → Checkpoint → Retreat → Resolve → Resume

```mermaid
sequenceDiagram
  participant AI as AI Service
  participant BE as Backend
  participant MQTT as MQTT
  participant R as Robot/Nav2
  participant FE as Frontend

  AI->>BE: LiveFire detection (existing)
  BE->>BE: Alert OPEN (correlate/dedupe)
  BE-->>FE: STOMP alert + notify
  BE->>BE: EmergencySession TRIGGERED (idempotent)
  BE->>MQTT: EMERGENCY_PAUSE
  MQTT->>R: cancel NavigateToPose + freeze executor
  R->>MQTT: EMERGENCY_PAUSED + progress snapshot
  MQTT->>BE: ACK/result
  BE->>BE: Persist MissionCheckpoint (durable)
  Note over BE,R: Retreat only after checkpoint persisted
  BE->>MQTT: EMERGENCY_RETREAT + SafePoints list
  MQTT->>R: ComputePathToPose rank + NavigateToPose
  R->>MQTT: RETREAT_SUCCEEDED / FAILED / NO_SAFE_POINT
  MQTT->>BE: session AT_SAFE_POINT | WAITING
  BE-->>FE: emergency status
  FE->>BE: POST /alerts/{id}/resolve
  BE->>BE: Alert RESOLVED; after-commit resume gate
  alt preconditions OK
    BE->>MQTT: RESUME_MISSION + checkpointVersion
    MQTT->>R: restore executor → next waypoint
    R->>MQTT: MISSION_RESUMED
    MQTT->>BE: confirm
    BE->>BE: Mission RUNNING; delete checkpoint
    BE-->>FE: resumed
  else blocked
    BE-->>FE: RESUME_BLOCKED + reason
    Note over BE: Checkpoint retained
  end
```

#### State — Mission (reuse existing enum)

```mermaid
stateDiagram-v2
  [*] --> QUEUED
  QUEUED --> RUNNING
  RUNNING --> PAUSED: emergency pause ACK + checkpoint
  PAUSED --> RUNNING: resume success
  PAUSED --> PAUSED: resume blocked / retry
  RUNNING --> COMPLETED
  RUNNING --> CANCEL_REQUESTED
  PAUSED --> CANCEL_REQUESTED
  CANCEL_REQUESTED --> CANCELLED
  RUNNING --> FAILED
  PAUSED --> FAILED
```

*Note:* API stubs `POST /missions/{id}/pause|resume` already exist but throw `MISSION_PAUSE_UNSUPPORTED`. Emergency path should implement real transitions; optional later: manual pause for non-fire.

#### State — EmergencySession (new)

```mermaid
stateDiagram-v2
  [*] --> TRIGGERED
  TRIGGERED --> PAUSING_MISSION
  PAUSING_MISSION --> CHECKPOINT_SAVED
  CHECKPOINT_SAVED --> SELECTING_SAFE_POINT
  SELECTING_SAFE_POINT --> RETREATING
  SELECTING_SAFE_POINT --> NO_ELIGIBLE_SAFE_POINT
  SELECTING_SAFE_POINT --> WAITING_FOR_RESOLUTION: stay-in-place
  RETREATING --> AT_SAFE_POINT
  RETREATING --> RETREAT_FAILED
  RETREAT_FAILED --> SELECTING_SAFE_POINT: fallback
  RETREAT_FAILED --> WAITING_FOR_RESOLUTION
  AT_SAFE_POINT --> WAITING_FOR_RESOLUTION
  NO_ELIGIBLE_SAFE_POINT --> WAITING_FOR_RESOLUTION
  WAITING_FOR_RESOLUTION --> RESUMING_MISSION: user resolve
  RESUMING_MISSION --> COMPLETED: resume OK + checkpoint deleted
  RESUMING_MISSION --> RESUME_BLOCKED
  RESUME_BLOCKED --> RESUMING_MISSION: retry
  RESUME_BLOCKED --> WAITING_FOR_RESOLUTION
  WAITING_FOR_RESOLUTION --> CANCELLED: mission cancelled
```

#### Components

```mermaid
flowchart LR
  subgraph BE
    LFI[LiveFireIngest / AlertEngine]
    ES[EmergencyOrchestrator]
    CP[CheckpointStore]
    SP[SafePointAPI]
    AR[AlertResolveAPI]
  end
  subgraph Robot
    ERC[EmergencyResponseController]
    SPS[SafePointSelector]
    HA[HazardAssessment P0]
    Nav[Nav2 NavigateToPose + ComputePathToPose]
    ME[MissionExecutor]
  end
  FE[FE Map + Incident + Status]
  LFI --> ES
  AR --> ES
  ES <--> MQTT
  MQTT <--> ERC
  ERC --> ME
  ERC --> SPS
  SPS --> HA
  SPS --> Nav
  SP --> FE
  ES --> FE
  CP --> ES
```

### C.1 Business workflow (happy path)

1. Mission RUNNING (patrol).
2. Valid FIRE alert created/correlated (existing pipeline).
3. BE creates/attaches **EmergencySession** (idempotent per missionExecution + open fire window).
4. BE requests **EMERGENCY_PAUSE** → Robot cancels Nav2 patrol goal → confirms pause.
5. BE persists **MissionCheckpoint** from confirmed `mission_step` progress (**before** retreat).
6. Mission status → `PAUSED` (or new `PAUSED_EMERGENCY` if enum extension approved — see decisions).
7. Robot loads Safe Points for active map/version → filters → **ComputePathToPose** rank → selects.
8. Robot **EMERGENCY_RETREAT** NavigateToPose to selected Safe Point (non-mission progress).
9. AT_SAFE_POINT / WAITING_FOR_RESOLUTION; FE shows status.
10. User taps **Đã xử lý sự cố** → BE sets Alert `RESOLVED` + `resolvedAt`/`resolvedBy` → after-commit enqueue resume.
11. Preconditions (no related OPEN fire, checkpoint valid, robot online, localization, map version, path to next waypoint).
12. **RESUME_MISSION** → Robot restores executor from checkpoint → NavigateToPose to next incomplete waypoint.
13. On confirmed resume success → BE marks mission RUNNING + **deletes checkpoint** same consistency boundary.
14. Patrol continues P3→P5.

### C.2 Sequence (logical)

```
AI Fire → BE Alert(OPEN) → notify FE
       → BE EmergencySession.TRIGGERED
       → MQTT EMERGENCY_PAUSE → Robot cancel Nav2 → EMERGENCY_PAUSED
       → BE persist Checkpoint → CHECKPOINT_SAVED
       → MQTT SELECT/RETREAT → Robot plan+go → RETREAT_SUCCEEDED
       → WAITING
User Resolve → BE Alert(RESOLVED) → RESUME_MISSION
       → Robot restore → MISSION_RESUMED → BE clear Checkpoint
```

### C.3 State machines

**Mission (reuse + extend carefully):**

- Keep existing statuses where possible.
- Prefer: use existing `PAUSED` once pause is implemented (today blocked by `MISSION_PAUSE_UNSUPPORTED`).
- Add runtime phases on EmergencySession rather than exploding Mission enum, unless product needs `PAUSED_EMERGENCY` distinct from future manual pause.

**EmergencySession (new persistent):**  
`TRIGGERED → PAUSING → CHECKPOINT_SAVED → SELECTING → RETREATING → AT_SAFE_POINT|NO_SAFE_POINT|RETREAT_FAILED → WAITING → RESUMING → COMPLETED|RESUME_BLOCKED|CANCELLED`

**Alert:** keep `OPEN` / `ACKNOWLEDGED` / `RESOLVED`. Resolve ≠ resume success.

### C.4 Safe Point data model (two options — pick in §E)

**Option A — Extend `EndpointType` with `SAFE` (or `SAFE_POINT`)**  
Pros: reuses Mapping CRUD, config sync, FE canvas, `MOVE_TO_POINT`.  
Cons: must update V32-style CHECK, robot `configuration.py`, OpenAPI/FE enums; need `priority`/`enabled` fields (or misuse status + metadata JSON).

**Option B — New `map_safe_point` table**  
Pros: clean priority/enabled/semantics; no patrol pollution.  
Cons: must extend **config sync snapshot** (today only zones+endpoints) or push Safe Points another way to Pi; duplicate placement UX wiring.

**Lean recommendation after deep audit:** **Option A** if we can add `priority` + `enabled` on `endpoint` (or encode priority in name/seq) and exclude `SAFE` from patrol zone assignment; else Option B + sync extension. Final call is yours.

Validation: reuse FE/BE occupancy + `SAFE_CLEARANCE_M`; Active Map / `robot_map_key` + `configuration_version` gates.

### C.5 Mission Checkpoint (proposed) — **critical for PATROL_ZONE**

`mission_emergency_checkpoint` (or columns on emergency_session):

- Links: `mission_id`, `mission_step_id`, `emergency_session_id`, `alert_id`(s)
- **Patrol leg snapshot:** `leg_index`, `next_waypoint_key` / pose, `completed_leg_keys[]`, `dwell_phase`, `return_to_start`, loop counters
- Non-patrol: next incomplete `mission_step` after freeze
- `robot_pose_at_pause`, `map_id`, `robot_map_key`, `configuration_version`, `checkpoint_version`
- Unique **one active** checkpoint per mission
- Deleted only after resume success confirmation

**Source of truth:** at pause ACK, **robot patrol state** is authoritative for mid-`PATROL_ZONE` leg; BE persists that snapshot **before** retreat. Between-step missions can freeze on `mission_step` statuses alone.

**Resume strategies (pick in §E):**  
**(R1)** Robot resumes same PATROL_ZONE step from `leg_index` (needs gateway suspend without failing batch).  
**(R2)** Cancel PATROL_ZONE step as interrupted → BE re-dispatches remaining legs as `MOVE_TO_POINT` sequence or truncated PATROL — heavier BE change, clearer MQTT.

### C.6 Safe Point Selector (on Pi)

1. Preconditions (localization, planner, map version, sensors fresh).
2. Filter enabled Safe Points.
3. Hard reject KEEP_OUT / known hazard cone / occupied / no clearance.
4. **Add** Nav2 `ComputePathToPose` client (new capability).
5. Rank by path length then priority; stable tie-break.
6. Retreat via `NavigateToPose`; exclusive vs patrol goals.
7. Fallback with attempt limits; else `NO_ELIGIBLE_SAFE_POINT`.

Hazard P0: viewing ray from fire bbox + camera TF + pose-at-capture (extend PoseHistory / fire metadata). Do **not** claim absolute fire XY.

### C.7 APIs (sketch)

- CRUD `/api/houses/{houseId}/maps/{mapId}/safe-points`
- `POST /api/alerts/{id}/resolve` (FIRE_SAFETY / OPEN→RESOLVED) → triggers resume orchestration
- Internal/robot: emergency pause/retreat/resume via MQTT operations or command envelope (audit exact topic with existing FULL protocol)

### C.8 MQTT (logical ops; prefer existing envelope)

Extend robot operations/command set rather than many topics:  
`EMERGENCY_PAUSE`, `EMERGENCY_RETREAT`, `RESUME_MISSION` + ACK/result statuses.  
Idempotency: `commandId`, `emergencySessionId`, `checkpointVersion`.  
No retained control commands.

### C.9 Frontend

- Map: Safe Point markers (distinct from WAYPOINT).
- Mission/Monitor: emergency status Vietnamese strings from spec §17.2.
- Incident: replace local dismiss with real resolve; show resume blocked reasons via STOMP.
- One-tap resolve → wait for realtime resume result (do not assume HTTP resolve == mission RUNNING).

---

## D. Implementation Plan (phased)

### Phase 0 — Audit & Design  
**Status: THIS DOCUMENT — await approval**

### Phase 1 — Safe Point Management
- **Repos:** BE, FE  
- **Add:** entity/repo/API; Flyway V79 `map_safe_point`; Map Studio UI  
- **Reuse:** MappingService validation patterns, canvas pickers  
- **Risks:** invalid cells; map version  
- **Tests:** A01–A11  
- **Rollback:** drop V79 only if never applied to prod; else feature-flag UI

### Phase 2 — Emergency Pause & Checkpoint
- **Repos:** BE, Robot, FE (status)  
- **Change:** implement real pause (remove/replace `MISSION_PAUSE_UNSUPPORTED` for emergency path); cancel Nav2; persist checkpoint; EmergencySession  
- **Wire:** LiveFire / Alert Engine → emergency trigger (after alert create, non-blocking)  
- **Tests:** B01–B09, C01–C10  
- **Risks:** race with STEP_RESULT; dual goals  
- **Rollback:** disable trigger flag; cancel leaves mission cancelable

### Phase 3 — Selector & Retreat
- **Repos:** Robot (primary), BE (session updates), FE status  
- **Add:** ComputePathToPose client; hazard cone P0; retreat coordinator  
- **Tests:** D01–D15, E01–E11  
- **Risks:** planner load on Pi; false hazard cones  
- **Rollback:** feature flag; pause-only mode without retreat

### Phase 4 — Resolve & Auto-Resume
- **Repos:** BE, FE, Robot  
- **Add:** `POST/PUT alerts/{id}/resolve`; after-commit resume; preconditions; checkpoint delete rules  
- **Fix:** FE local resolve → real API  
- **Tests:** F01–F20  
- **Risks:** resolve without resume; duplicate resolve  
- **Rollback:** resolve still works; resume flag off leaves PAUSED + checkpoint

### Phase 5 — FE realtime polish
- Emergency panel, Safe Point viz, blocked reasons, no duplicate submit  
- **Tests:** refresh mid-flow, STOMP ordering

### Phase 6 — Gazebo & regression
- Spec scenario §21; 5 core flows; benchmarks §22  
- **No real fire**

**P1 RGB-D:** deferred after P0 hazard works.

---

## E. Decisions needing your confirmation

1. **Pause semantics:** Use existing `MissionStatus.PAUSED` (must also unlock `MissionStateMachine`) vs add `PAUSED_EMERGENCY`?
2. **Safe Point storage:** **A** extend `EndpointType` + config sync vs **B** new `map_safe_point` table (+ sync)?
3. **Mid-patrol resume:** **R1** resume same `PATROL_ZONE` from leg index vs **R2** interrupt step + re-dispatch remaining legs?
4. **Retreat transport:** Dedicated emergency MQTT command (recommended) vs `MOVE_TO_POINT` inside/outside WORKFLOW?
5. **Resolve API:** FIRE_SAFETY only? Who may resolve (OWNER / ADMIN / MEMBER)?
6. **Related OPEN fires for resume gate:** Reuse `findOpenFireForRobot` window vs stricter `correlation_key`?
7. **No Safe Point / retreat fail:** Stay PAUSED in place (recommended) vs cancel mission?
8. **Teleop during emergency:** Block vs allow override?
9. **ComputePathToPose ActionClient on Pi:** approve for path-length ranking?
10. **KEEP_OUT during retreat:** BE-only check (status quo) vs add Nav2 keepout filter / robot geofence for MVP?
11. **Hazard P0:** Phase 3 with KEEP_OUT-only first, cone later — OK?
12. **Gazebo:** add KEEP_OUT near injected hazard for D04/D05?

---

## F. Acceptance criteria (Phase 0 exit)

- [x] AS-IS documented with source references  
- [x] Gaps and blockers listed  
- [x] TO-BE sketched without inventing unverified production IDs  
- [x] Phased plan + decisions for owner  
- [ ] **Owner approval before any code**

---

## G. Explicit non-actions until approval

- No code changes  
- No Flyway V79+  
- No AI model/threshold changes  
- No production deploy  
- No merge of unrelated cleanup

---

## H. File / class impact map (estimate; final names after approval)

### Backend (BE-HSMIBot)
| Action | Path |
|--------|------|
| Modify | `mission/execution/MissionExecutionService.java` — real pause/resume for emergency |
| Modify | `mission/service/MissionService.java` / `MissionController.java` — wire pause/resume; fix resume stub currently transitioning to PAUSED |
| Modify | `fire/live/LiveFireIngestService.java` or AlertEngine hook — non-blocking emergency trigger after alert |
| Modify | `alert/api/AlertController.java` + service — `resolve` for FIRE_SAFETY |
| Add | `emergency/*` orchestrator, session entity/repo, checkpoint entity/repo |
| Add | Flyway `V79__map_safe_point.sql` (+ optional emergency_session / checkpoint) |
| Add | Safe Point CRUD under mapping controllers |
| Reuse | `PoseHistoryService`, `AlertEngineService` correlation, KEEP_OUT zones, MQTT cancel publishers |

### Robot (HSMIBot)
| Action | Path |
|--------|------|
| Modify | `robot_agent/adapters/nav2_navigation.py` — add ComputePathToPose client; exclusive goal ownership |
| Modify | Mission / full session executor — pause gate, ignore stale STEP_RESULT |
| Add | Emergency controller + Safe Point selector + hazard P0 (optical ray) |
| Reuse | `cancel_goal`, Nav2 BT already uses ComputePathToPose internally (`navigate_to_pose_no_wait.xml`) |

### Frontend (FE-Web-HSMIBot)
| Action | Path |
|--------|------|
| Modify | `AppLayout.tsx` — replace local `handleResolveIncident` with real resolve API |
| Modify | Map Studio / SlamCanvas — Safe Point layer (reuse `SAFE_CLEARANCE_M` / occupancy validators) |
| Modify | Incidents / Notifications — “Đã xử lý sự cố” + emergency status strip |
| Reuse | STOMP house realtime; endpoint placement UX |

### AI Service
| Action | Path |
|--------|------|
| None for P0 | Keep thresholds/hits; optionally pass frame timestamp / bbox already present — **no model change** |

---

## I. Recommended defaults (if you want a fast approve)

| # | Recommendation |
|---|----------------|
| 1 | Reuse `MissionStatus.PAUSED`; unlock state machine; phases on `EmergencySession` |
| 2 | **Safe Point = `EndpointType.SAFE`** + extend config sync/CHECK; exclude from patrol assignment; add `priority` (and use status/enabled) |
| 3 | **R1** mid-patrol resume from leg index (robot reports leg on pause ACK) — closest to BR-24/25 |
| 4 | Retreat via **dedicated emergency command**, not fake WORKFLOW steps |
| 5 | Resolve: `FIRE_SAFETY` OPEN→RESOLVED; OWNER (confirm MEMBER) |
| 6 | Resume gate: `findOpenFireForRobot`-style (house+robot+OPEN/ACK in window) |
| 7 | No Safe Point → stay PAUSED in place |
| 8 | Block teleop while emergency active |
| 9 | Add ComputePathToPose ActionClient (`/full/...` or planner ns — verify on Pi) |
| 10 | MVP: BE KEEP_OUT + path rank; Nav2 keepout filter = follow-up |
| 11 | Phase 2 pause+checkpoint before retreat; Phase 3 KEEP_OUT then cone |
| 12 | Gazebo KEEP_OUT near fake fire |

**Deep-audit sources merged:** Mission Execution, Fire/Alert, Map/Nav2 feasibility (session subagents).

**Awaiting your approval / answers to §E before any implementation.**
