# HSMIBot Emergency Response & Mission Recovery — Final Report

**Date:** 2026-11-28  
**Branch (all repos):** `feat/endpoint-type-safe`  
**Status:** Core Phases 1–5 implemented and committed locally. **Phase 6 Gazebo E2E / full regression / hardware benchmarks not fully executed.**  
**Not done:** push, production deploy, production migrate.

---

## A. Executive Summary

| Phase | Scope | Result |
|-------|--------|--------|
| 1 | `EndpointType.SAFE` + V79 CHECK | **Done** (committed earlier) |
| 2 | Fire → pause, checkpoint, motion lock | **Done** + no-mission durable via OPEN FIRE + severity history |
| 3 | SAFE selection + KEEP_OUT + retreat ops | **Done** (selector + ComputePath client + MQTT ops); full Nav2-on-Pi E2E not run here |
| 4 | OWNER resolve + auto resume/unlock | **Done** (`PUT /api/alerts/{id}/resolve`) |
| 5 | FE realtime / resolve UX | **Done** (FE commit) |
| 6 | Gazebo E2E, full regression, perf | **Partial** — unit/contract tests only; Gazebo scenario & Pi benchmarks **not run** |

**Readiness for review:** suitable for code review and non-prod integration testing. **Not** ready to claim production acceptance criteria 1–34 all proven.

**Remaining blockers / gaps:**
1. Gazebo Fortress end-to-end happy path not executed in this session (no sim artifact).  
2. Raspberry Pi / VPS performance numbers not measured (no fabricated numbers).  
3. P1 hazard cone: not implemented (P0 KEEP_OUT only) — camera/TF evidence not certified.  
4. Full 5-core-flow regression suite not fully re-run (focused emergency suites PASS).  
5. No-mission path: BE lock via OPEN FIRE alert (no `gateway_command` without `mission_step`) — fail-closed teleop; robot `emergency_lock.json` still required.

---

## B. Architecture (TO-BE implemented)

```text
AI FIRE → LiveFireIngest → Alert
        → FireEmergencyPauseService
             ├─ RUNNING mission → context_json.emergency + EMERGENCY_PAUSE
             └─ no mission → severity_history EMERGENCY_SESSION + EMERGENCY_PAUSE(noMission)
Robot: cancel Nav2 → checkpoint STEP_RESULT EMERGENCY_PAUSED
BE: mission PAUSED + checkpoint
     → EMERGENCY_SELECT_SAFE → robot ranks SAFE (ComputePath + KEEP_OUT)
     → EMERGENCY_RETREAT → NavigateToPose (ops, not WORKFLOW)
OWNER: PUT /alerts/{id}/resolve
     → RESUME_MISSION (with checkpoint) or EMERGENCY_UNLOCK
BE: MISSION_RESUMED → clear emergency key, mission RUNNING
```

Emergency state machine (context phases):  
`PAUSING_MISSION` → `PAUSED_EMERGENCY` → `SELECTING_SAFE` / `RETREATING` → `AT_SAFE_WAITING` → `RESUMING` → (cleared)  
or `RESUME_BLOCKED` / `RETREAT_BLOCKED`.

---

## C. Database

**New tables:** 0  
**New columns:** 0  
**Migration:** V79 CHECK-only (Phase 1; non-prod verified earlier)

| Table / field | Use |
|---------------|-----|
| `endpoint.endpoint_type=SAFE` | Safe candidates |
| `mission.status=PAUSED` | Emergency pause |
| `mission.context_json.emergency` | Session, checkpoint, SAFE selection, resume intent |
| `gateway_command` | Bound pause/resume STEP_RESULT identity (requires mission_step) |
| `alert` OPEN/RESOLVED | Incident + no-mission lock signal |
| `alert_severity_history` | `source_type=EMERGENCY_SESSION`, reason JSON (no-mission) |

Cleanup: `EmergencyContexts.clearEmergency` removes **only** key `emergency`.

---

## D. Data flow (concrete)

| Question | Answer |
|----------|--------|
| SAFE source | Config sync WorldModel (`endpoint_type=SAFE`, `ACTIVE`) |
| Config version | WorldModel `map_version` / config sync version |
| Pose / map | Robot localization + active Nav2 map (not FE raster) |
| Path planning | `nav2_compute_path.py` ComputePathToPose client + `safe_point_selector.py` |
| KEEP_OUT | Zone type KEEP_OUT polygons; point + path sampling reject |
| Path length | Σ hypot between consecutive path poses |
| Checkpoint | `FullRos._snapshot_checkpoint` → `Patrol.leg` = in-progress incomplete leg |
| Resume data | `context_json.emergency.checkpoint` + RESUME_MISSION params |
| Cleanup | `MissionExecutionService.confirmEmergencyResume` |

---

## E. API & MQTT

**HTTP:** `PUT /api/alerts/{id}/resolve` — OWNER only; returns AlertResponse after resolve + resume/unlock dispatch.

**Ops:** `EMERGENCY_PAUSE`, `EMERGENCY_SELECT_SAFE`, `EMERGENCY_RETREAT`, `RESUME_MISSION`, `EMERGENCY_UNLOCK`

**STEP_RESULT actions:** `EMERGENCY_PAUSED`, `MISSION_RESUMED`

ACK ≠ execution success (unchanged principle).

---

## F. ROS 2 / Nav2

| Piece | Location |
|-------|----------|
| NavigateToPose | Existing `/full/navigate_to_pose` via `NavigationExecution` |
| ComputePathToPose | `robot_agent/adapters/nav2_compute_path.py` (new) |
| Cancel | `stop_cleanly` / `cancel_current_goal` |
| SAFE selector | `robot_agent/emergency/safe_point_selector.py` |
| KEEP_OUT | `robot_agent/emergency/keep_out.py` |
| Motion lock | `emergency_motion_lock` + `emergency_lock.json` |

---

## G. Frontend

**Commit:** `d854aa7` — `web/src/features/emergency/*`, AppLayout resolve path, mission/alert API helpers.  
See `docs/EMERGENCY_RESPONSE_PHASE5_NOTES.md`.

---

## H. Test results (this session)

| Suite | Result |
|-------|--------|
| `MqttContractTest` | PASS (5) |
| `EmergencyContextsTest` | PASS (2) |
| `TeleopServiceTest` + `TeleopFastPathTest` | PASS (41) |
| `test_emergency_pause.py` | PASS (5) |
| `test_emergency_retreat.py` | PASS (3) |
| `robot_agent test_safe_point_selector.py` | PASS (4) |
| `test_patrol.py` (earlier Phase 2) | PASS (29) |
| Gazebo E2E | **NOT RUN** |
| Full mapping/face/voice regression | **NOT RUN** as full suite |
| Pi CPU/RAM benchmarks | **NOT MEASURED** |

---

## I. Performance

No production-like samples collected. Methodology reserved for Phase 6 on target hardware. Do not treat this report as containing benchmark numbers.

---

## J. Git changes

| Repo | Phase | Commit | Message (short) |
|------|-------|--------|-----------------|
| BE | 1 | `4f58fcb` | EndpointType.SAFE |
| FE | 1 | `7296198` | SAFE in studio |
| HSMIBot | 1 | `423e572` | Config SAFE |
| BE | 2 | `8236143` | Fire pause + no-mission lock |
| HSMIBot | 2 | `b1813a3` | EMERGENCY_PAUSE + checkpoint |
| BE | 3–4 | `a683ab1` | SAFE retreat + OWNER resolve/resume |
| BE | 4 notes | `3e8af4b` | Phase 4 notes tweak |
| HSMIBot | 3–4 | `eb43fdf` | Selector + ComputePath + retreat + resume/unlock |
| FE | 5 | `d854aa7` | Emergency FE realtime / resolve |
| BE | Final report | `62a0fab` | Final report |

**Working trees:** performance/database catalog WIP under BE remains **untracked** (out of scope).  
**Push:** none.  
**Follow-up:** `MqttContract` ACK detail aligned to `EMERGENCY_SELECT_SAFE` (was stale `SELECT_SAFE`).

---

## K. Risks & limitations

- Fire localization / absolute safety: **not** claimed.  
- KEEP_OUT is configured geometry, not fire physics.  
- Hazard cone P1: **not shipped**.  
- No-mission BE cannot bind `gateway_command` (NOT NULL mission_step).  
- Resume requires robot online + valid checkpoint + no OPEN FIRE.  
- Dual agents caused transient file churn; final commits re-validated with compile + focused tests.

---

## L. Demo guide (non-prod)

1. Create ACTIVE SAFE endpoints on map (Mapping UI).  
2. Create patrol mission P1–P5; start mission.  
3. Inject FIRE (live fire ingest / sim) after P1–P2.  
4. Observe mission → PAUSED; `context_json.emergency.checkpoint.legIndex=2`.  
5. Robot evaluates SAFE (logs / OPERATION_ACK detail).  
6. OWNER: `PUT /api/alerts/{id}/resolve` (or FE “Đã xử lý”).  
7. Expect RESUME_MISSION → continue from P3; emergency key cleared after `MISSION_RESUMED`.

Gazebo inject path: use existing Fortress + test fire injection only in sim (not production).

---

## M. Deployment & rollback (plan only)

1. BE first (MQTT contracts + resolve API).  
2. Robot gateway + agent (ops handlers).  
3. FE last.  
4. V79 only if target DB not yet migrated (never on prod without sign-off).  
5. Smoke: SAFE CRUD, patrol without fire, fire pause, resolve, teleop blocked during OPEN FIRE.  
6. Rollback: redeploy previous images; V79 CHECK is additive (SAFE still valid if unused).

---

## Acceptance criteria snapshot

Proven in code/unit tests: SAFE type, pause/checkpoint semantics, KEEP_OUT ranking unit tests, OWNER resolve API, FE emergency UX, 0 new tables/columns, no AI threshold changes, no push/prod migrate.

**Not proven here:** Gazebo full E2E (criteria 29), full core-flow regression (30), measured latency/CPU (I), Pi ComputePath under load, hazard cone.

---

*End of final report.*
