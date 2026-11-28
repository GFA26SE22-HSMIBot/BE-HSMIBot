# Emergency Response — Phase 2 Report  
**Fire Emergency Pause & Mission Checkpoint** (no Safe Point / retreat / auto-resume)

**Date:** 2026-11-28  
**Branches:** `feat/endpoint-type-safe` on BE-HSMIBot, FE-Web-HSMIBot, HSMIBot  
**Status:** Phase 2 implementation complete locally — **awaiting owner review**.  
**Not done:** Phase 3+, push, deploy, production migrate.

---

## Phase 1 completion record (prerequisite)

| Repo | Branch | Commit |
|------|--------|--------|
| BE-HSMIBot | `feat/endpoint-type-safe` | `4f58fcbc9fb465b945cba06b8599cb1189ec4360` |
| FE-Web-HSMIBot | `feat/endpoint-type-safe` | `7296198ae00165131eb8d87a033a7ddd9031cff5` |
| HSMIBot | `feat/endpoint-type-safe` | `423e5723e79e05067b989a112ffd3664a6527b26` |

- V79 applied on non-prod Docker Postgres (`hsmibot-p1-v79:55432` / `hsmibot_phase1`) only.  
- No push / no production migrate.

---

## 1. AS-IS → TO-BE

### AS-IS
- Live fire alert creates Alert + evidence upload; Mission continues.  
- OPERATION rejects when journal/Nav2 busy.  
- Mission user pause API returns `MISSION_PAUSE_UNSUPPORTED`.  
- `context_json` mainly stores per-step outputs under `steps`.  
- Teleop blocked for RUNNING / CANCEL_REQUESTED / RECONCILING only.

### TO-BE (Phase 2 only)
- Valid FIRE alert → durable `context_json.emergency` + ops `EMERGENCY_PAUSE`.  
- Robot cancels Nav2, locks motion, snapshots patrol progress, returns `STEP_RESULT` with `action=EMERGENCY_PAUSED`.  
- Backend persists checkpoint, sets `mission.status=PAUSED`, does **not** complete the step.  
- Duplicate fire events link alerts; do not overwrite checkpoint / session.  
- No Safe Point selection, ComputePathToPose, retreat, or auto-resume.  
- **0 new tables / 0 new columns.**

---

## 2. Fire trigger integration point

**Entry:** `LiveFireIngestService` after `alertId` is known (correlate / create / resume paths).  
**Hook:** `triggerEmergencyPause(robotId, houseId, alertId)` → `FireEmergencyPauseService.onFireAlert`.  
**Ordering:** alert first → emergency pause afterCommit publish → media upload continues independently.  
**Not used as trigger:** realtime overlay / STOMP-only fire UI events.

```
FIRE episode → Alert (alertId)
            → FireEmergencyPauseService.onFireAlert
                 ├─ no RUNNING mission → ops EMERGENCY_PAUSE (noMission=true) + robot lock only
                 └─ RUNNING mission → context_json.emergency (PAUSING) + bind gateway_command
                      → afterCommit LocalizationService.publish(EMERGENCY_PAUSE)
            → (async) evidence upload
```

---

## 3. Files / classes / methods changed

### BE-HSMIBot
| File | Change |
|------|--------|
| `mission/emergency/EmergencyContexts.java` | **Add** — merge helpers for `context_json.emergency` |
| `mission/emergency/FireEmergencyPauseService.java` | **Add** — `onFireAlert`, dedupe, afterCommit publish |
| `fire/live/LiveFireIngestService.java` | Hook after alertId; `ObjectProvider<FireEmergencyPauseService>` |
| `workflow/mqtt/MqttContract.java` | `OPERATIONS` + `EMERGENCY_PAUSE`; `successAction` + `emergencyPaused` |
| `workflow/mqtt/MqttCommandService.java` | Skip patrol validate; `confirmEmergencyPause` path |
| `mission/execution/MissionExecutionService.java` | `confirmEmergencyPause` → PAUSED + checkpoint |
| `robot/service/TeleopService.java` | `MOTION_OWNED` includes `PAUSED` |
| `docs/mqtt-v2.schema.json` | OPERATION / ACK enum + EMERGENCY_PAUSE params |
| `test/.../EmergencyContextsTest.java` | Sibling field preserve |
| `test/.../MqttContractTest.java` | EMERGENCY_PAUSED success shape |

### HSMIBot
| File | Change |
|------|--------|
| `full_protocol.py` | `EMERGENCY_OPERATIONS`, param/output validators |
| `full_engine.py` | Busy-bypass `EMERGENCY_PAUSE`; lock file; teleop block; dispatch block |
| `full_ros.py` | `emergency_pause`, `_snapshot_checkpoint`, motion lock |
| `schema/mqtt-v2.schema.json` + `docs/contracts/mqtt-v2/...` | Same OPERATION branch |
| `test/test_emergency_pause.py` | Protocol + P1/P2→P3 checkpoint |

### FE-Web-HSMIBot
No Phase 2 code changes (pause is robot/backend driven).

---

## 4. Database row before / after emergency

**Schema:** unchanged (no migration in Phase 2).

| Field | Before (patrol) | After pause confirmed |
|-------|-----------------|------------------------|
| `mission.status` | `RUNNING` | `PAUSED` |
| `mission.context_json` | `{ "steps": {...} }` | `{ "steps": {...}, "emergency": { ... checkpoint ... } }` |
| `mission_step.status` (bound) | `DISPATCHED` / `RUNNING` | `RUNNING` (not COMPLETED) |
| `gateway_command.status` | `DELIVERED` / `RECEIVED` | stays `RECEIVED` (not ACKED) |
| `alert` | OPEN fire | unchanged / linked via `alertIds` |

---

## 5. `context_json.emergency` structure (actual)

```json
{
  "sessionId": "<uuid>",
  "phase": "PAUSED_EMERGENCY",
  "pauseReason": "FIRE_DETECTED",
  "alertId": 42,
  "alertIds": [42],
  "missionId": 9,
  "robotId": 1,
  "houseId": 1,
  "checkpointVersion": 1,
  "triggeredAt": "2026-11-28T06:00:00Z",
  "pausedAt": "2026-11-28T06:00:02Z",
  "boundCommandId": 1001,
  "missionStepId": 2002,
  "boundAction": "PATROL_ZONE",
  "checkpoint": {
    "legIndex": 2,
    "completedStops": 2,
    "waypointCount": 5,
    "routeLength": 6,
    "loopIndex": 0,
    "phase": "NAVIGATING",
    "incompleteWaypointIndex": 2,
    "action": "PATROL_ZONE"
  }
}
```

Phases: `PAUSING_MISSION` → `PAUSED_EMERGENCY` (or `PAUSE_FAILED` reserved).

---

## 6. MQTT contract

### OPERATION request (`…/operations`)
```json
{
  "schemaVersion": 2,
  "type": "OPERATION",
  "robotId": "hsmibot",
  "requestId": "<uuid>",
  "operation": "EMERGENCY_PAUSE",
  "sentAt": "...Z",
  "expiresAt": "...Z",
  "params": {
    "sessionId": "<uuid>",
    "missionId": 9,
    "alertId": 42,
    "commandId": 1001,
    "missionStepId": 2002,
    "pauseReason": "FIRE_DETECTED",
    "checkpointVersion": 1
  }
}
```

No-mission: `params.noMission=true` (no missionId/commandId).

### OPERATION_ACK
- Accepted statuses include `EMERGENCY_PAUSED` / `EMERGENCY_LOCKED_NO_MISSION`.  
- **ACK ≠ stopped.** Stop proof is `STEP_RESULT` + Backend confirm.

### STEP_RESULT (execution result)
```json
{
  "type": "STEP_RESULT",
  "status": "SUCCEEDED",
  "output": {
    "action": "EMERGENCY_PAUSED",
    "sessionId": "<uuid>",
    "alertId": 42,
    "checkpoint": { "legIndex": 2, "completedStops": 2, "waypointCount": 5, "phase": "NAVIGATING", "...": "..." }
  },
  "error": null
}
```

Lifecycle: **persisted emergency (DB)** → **published OPERATION** → **ACK** → **robot stop + STEP_RESULT** → **Backend `confirmEmergencyPause`** → RESULT_ACK.

---

## 7. Mission Executor checkpoint semantics (R1)

| Item | Location / meaning |
|------|--------------------|
| Executor | `FullRos` + `Patrol` in `full_ros.py`; driven by `FullEngine` |
| `legIndex` var | `Patrol.leg` (0-based) |
| Update time | Starts at 0; `_next_leg()` increments **after** a stop is recorded |
| Waypoint completion | Stop appended in dwell/effect completion path before `_next_leg` |
| Loop / return | `patrol_route` may append return-to-start; `leg >= waypointCount` ⇒ return leg |
| Phase | `NAVIGATING` / `DWELLING` / `EFFECT` / `IDLE` / `NO_MISSION` |
| Progress to BE | Emergency uses robot snapshot only (not FE; not stale BE progress) |
| Cancel | `emergency_pause` → `execution.stop_cleanly()`; unconfirmed → `EMERGENCY_STOP_UNCONFIRMED`, lock kept |

**Semantics:** `legIndex` = **in-progress / incomplete** leg.  
Example: P1+P2 done, driving to P3 ⇒ `legIndex=2`, `completedStops=2`, `waypointCount=5` ⇒ progress **2/5**, resume target **P3**.

Race at exact waypoint completion: snapshot taken **before** clearing patrol; stops already appended ⇒ completedStops includes that stop; leg already advanced if `_next_leg` ran — next incomplete leg is still correct for Phase 4.

---

## 8. Sequence diagram

```mermaid
sequenceDiagram
  participant AI as LiveFireIngest
  participant FE as FireEmergencyPauseService
  participant DB as Mission/context_json
  participant MQTT as Ops+Command MQTT
  participant R as FullEngine/FullRos
  participant Nav as Nav2

  AI->>FE: onFireAlert(robot, house, alertId)
  FE->>DB: emergency phase=PAUSING + bind commandId
  Note over FE,MQTT: afterCommit (no TX held)
  FE->>MQTT: OPERATION EMERGENCY_PAUSE
  MQTT->>R: validate + emergency_pause
  R->>R: snapshot checkpoint (legIndex)
  R->>Nav: stop_cleanly / cancel goal
  R->>R: emergency_lock.json + motion lock
  R->>MQTT: OPERATION_ACK EMERGENCY_PAUSED
  R->>MQTT: STEP_RESULT EMERGENCY_PAUSED + checkpoint
  MQTT->>FE: MqttCommandService
  FE->>DB: confirmEmergencyPause → PAUSED + checkpoint
  MQTT->>R: RESULT_ACK
```

---

## 9. JSON concurrency strategy

| Writer | Method | Fields | Full-row? | Lost-update risk |
|--------|--------|--------|-----------|------------------|
| `EmergencyContexts.putEmergency` | read-merge-write root | `emergency` only | Yes (text column) | Mitigated: always re-read root; preserve `steps` |
| `MissionExecutionService` settle/output | read-merge `steps` | `steps` | Yes | Concurrent with emergency: both re-read; last writer wins for whole document — **risk if settle runs during pause** |
| `confirmEmergencyPause` | via EmergencyContexts | `emergency` + status | Yes | Uses mission lock (`execution.lock`) |

**Controls:**
- Mission row lock in `confirmEmergencyPause` / fire trigger.  
- Emergency path does **not** call `complete()` / advance.  
- Duplicate fire only updates `alertIds`, never overwrites existing `checkpoint`.  
- Residual risk: a late normal `steps` writer vs emergency writer without version column — documented; no new column in Phase 2. Prefer keep emergency writers on locked mission path.

---

## 10. Restart recovery strategy

| Scenario | Behavior |
|----------|----------|
| BE restart before publish | `context_json.emergency` phase `PAUSING` durable; republish can be added later; Phase 2 relies on re-fire / ops retry window |
| BE restart after publish | Checkpoint arrives via STEP_RESULT idempotency + sessionId check |
| Robot restart before checkpoint | `emergency_lock.json` + `emergency_motion_lock` restored; **no auto mission continue** (`dispatchable` false) |
| Robot restart after checkpoint | Lock file still present; BE already PAUSED |
| MQTT reconnect | Journal STEP_RESULT / OPERATION_ACK cache replay |
| Lost execution result | Mission stays RUNNING/PAUSING; lock still on robot; operator sees emergency; no silent resume |
| Checkpoint persist fail | Robot keeps lock; BE does not ACK as completed step |

**Blocker (documented):** no-mission fire has **no BE durable lock row** without a new table; durability is robot-local `emergency_lock.json` + alert only.

---

## 11. Test results

### Automated
| Suite | Result |
|-------|--------|
| `MqttContractTest` | PASS (incl. EMERGENCY_PAUSED) |
| `EmergencyContextsTest` | PASS |
| `test_emergency_pause.py` (5) | PASS |
| `test_patrol.py` (29) | PASS (regression) |
| BE compile | PASS |

### Evidence: P1, P2 done → fire while going to P3
Unit: `CheckpointSemanticsTest.test_p1_p2_done_going_to_p3_snapshots_leg_index_2`  
Expected / observed:
- `legIndex=2`, `completedStops=2`, `waypointCount=5`  
- phase `NAVIGATING`  
- `emergency_pause` clears patrol, sets motion lock, calls `stop_cleanly`  
- teleop drive rejected with `EMERGENCY_MOTION_LOCKED`  
- zero twist (E-Stop) still allowed at engine gate

### Checklist (manual / integration still open on hardware)
1–27 from Phase 2 spec: unit/protocol cover 1,3,9,10,17,20–22,25 (partial),26; hardware MQTT end-to-end (14–16,18–19,23–24,27) **not executed on robot in this session**.

---

## 12. Baseline failures / new regressions

- Pre-existing FE `dashboardSensors` failure: unrelated, unchanged.  
- Patrol suite green after emergency_lock path fix (`journal.directory`).  
- No new schema tables/columns.

---

## 13. Performance impact

- Extra afterCommit MQTT OPERATION (~small JSON).  
- `emergency_pause` waits up to ~2s for Nav2 idle confirmation (bounded).  
- Local `emergency_lock.json` write best-effort.  
- No costmap/path persistence.

---

## 14. Remaining blockers / notes

1. **No-mission BE durable lock (mitigated):** OPEN/ACKNOWLEDGED FIRE alert + `alert_severity_history` (`source_type=EMERGENCY_SESSION`, reason JSON) + `EmergencyMotionGuard` / teleop gate. Still no `gateway_command` without `mission_step`. Robot `emergency_lock.json` remains required for local motion ownership.  
2. **`MissionStateMachine` forbids `PAUSED` via API** — emergency sets status directly in executor (intentional); user pause/resume still unsupported.  
3. **Republish of PAUSING after BE crash** before robot ACK is not yet a scheduled reconciler (durable intent exists in JSON / OPEN alert).  
4. **mqtt-v2.schema.json** three copies updated for EMERGENCY_PAUSE; pre-existing byte drift between BE/HSMIBot copies may remain outside this branch.

---

## 15. Acceptance criteria mapping

| Criterion | Status |
|-----------|--------|
| FIRE → emergency pause | Implemented (LiveFire hook) |
| Robot stops Nav2 | Implemented (`stop_cleanly` + confirm wait) |
| No new waypoint dispatch | Implemented (`dispatchable` / motion lock) |
| Checkpoint = real progress | Implemented (`Patrol.leg` snapshot) |
| `mission.status=PAUSED` | Implemented |
| `context_json.emergency` durable | Implemented |
| Other JSON fields preserved | Implemented via merge helper |
| Lock across robot restart | Implemented (`emergency_lock.json`) |
| Duplicate fire no new session/checkpoint overwrite | Implemented |
| No lost update (best-effort) | Merge + mission lock; residual noted |
| 0 new tables/columns | Met |
| No Phase 3 started | Met |

---

## 16. Stop point

**Phase 2 complete for review.**  
Do **not** start Phase 3 (Safe Point selection / retreat).  
Do **not** push, deploy, or migrate production.
