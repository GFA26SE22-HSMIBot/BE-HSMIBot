# HSMIBot Emergency Response & Mission Recovery — Final Report

**Date:** 2026-11-28  
**Branch (all repos):** `feat/endpoint-type-safe`  
**Phase 6 mode:** Verification **without Gazebo** (deferred by request).  
**Status:** Phases 1–5 implemented; Phase 6 verification + in-scope fixes committed locally.  
**Not done:** push, production deploy, production migrate, Gazebo Fortress E2E, Pi/VPS hardware benchmarks.

Companion: [`EMERGENCY_RESPONSE_PHASE6_VERIFICATION.md`](./EMERGENCY_RESPONSE_PHASE6_VERIFICATION.md)

---

## A. Executive Summary

| Phase | Scope | Result |
|-------|--------|--------|
| 0–1 | Plan + `EndpointType.SAFE` + V79 CHECK | **Done** |
| 2 | Fire → pause, checkpoint, motion lock | **Done** + no-mission BE durability via OPEN FIRE + `EMERGENCY_SESSION` history |
| 3 | SAFE selection + KEEP_OUT + retreat ops | **Done**; auto-`EMERGENCY_RETREAT` after `SAFE_SELECTED` wired in Phase 6 |
| 4 | OWNER resolve + auto resume/unlock | **Done** |
| 5 | FE realtime / resolve UX | **Done**; BE wire phase aliases fixed in Phase 6 |
| 6 | Verification (no Gazebo) | **Partial** — contract/unit/integration PASS; Gazebo **SKIPPED**; hardware perf **NOT MEASURED** |

**Deploy readiness:** suitable for **non-prod integration review**. **Not** ready to claim all acceptance criteria 1–34 as VERIFIED with live robot/Gazebo evidence.

**Remaining gaps:**
1. Gazebo Scenarios A–G — **SKIPPED**.  
2. Pi/VPS latency/CPU — **NOT MEASURED**.  
3. Hazard cone P1 — **NOT IMPLEMENTED**.  
4. No-mission retreat state not mirrored into BE `context_json` (robot-local + OPEN alert only).  
5. Full FE suite: 1 **baseline** failure in `dashboardSensors.test.tsx` (copy), unrelated to emergency.

---

## B. Architecture (implemented)

```text
AI FIRE → LiveFireIngest → Alert
        → FireEmergencyPauseService
             ├─ RUNNING mission → context_json.emergency + EMERGENCY_PAUSE
             └─ no mission → severity_history EMERGENCY_SESSION + EMERGENCY_PAUSE(noMission)
Robot: cancel Nav2 → checkpoint STEP_RESULT EMERGENCY_PAUSED (+ auto-select; noMission → auto-retreat)
BE: mission PAUSED + checkpoint
     → EMERGENCY_SELECT_SAFE → ComputePath + KEEP_OUT ranking
     → (Phase 6) SAFE_SELECTED ACK → EMERGENCY_RETREAT
OWNER: PUT /alerts/{id}/resolve
     → RESUME_MISSION (checkpoint) or EMERGENCY_UNLOCK
BE: MISSION_RESUMED → clear emergency key only → RUNNING
```

**Emergency phases (BE):**  
`PAUSING_MISSION` → `PAUSED_EMERGENCY` → `RETREATING` (after SAFE_SELECTED) → `AT_SAFE_WAITING` → `RESUMING` → cleared  
or `RESUME_BLOCKED` / stay `PAUSED_EMERGENCY` when retreat blocked.

---

## C. Database

| Claim | Evidence |
|-------|----------|
| New tables | **0** |
| New columns | **0** |
| Migration | **V79** CHECK-only (`WAYPOINT|CHARGER|PARK|SAFE`) |
| Absent tables | No `map_safe_point`, `emergency_session`, `mission_checkpoint` |
| Absent column | No `mission.pause_reason` |

| Table / field | Read / write |
|---------------|--------------|
| `endpoint.endpoint_type=SAFE` | Mapping CRUD; config sync to robot |
| `mission.status=PAUSED/RUNNING` | Pause / resume confirm |
| `mission.context_json.emergency` | Session, checkpoint, selection, retreat, resolve intent |
| `gateway_command` | Bound STEP_RESULT identity (requires `mission_step`) |
| `alert` OPEN/RESOLVED | Incident + no-mission lock signal |
| `alert_severity_history` | `source_type=EMERGENCY_SESSION` reason JSON |
| `alert_evidence` | Unchanged evidence pipeline |

Cleanup: `EmergencyContexts.clearEmergency` removes **only** key `emergency` (siblings like `steps` preserved — unit-tested).

---

## D. Data flow (concrete)

| Topic | Implementation |
|-------|----------------|
| SAFE source | WorldModel config cache (`SAFE` + `ACTIVE`) |
| Planning | `Nav2ComputePathAdapter` / ComputePathToPose |
| Ranking | Path length Σ + `endpoint_id` tie-break; KEEP_OUT reject |
| Checkpoint | Robot patrol snapshot → STEP_RESULT → BE `confirmEmergencyPause` |
| Resume | `context_json.emergency.checkpoint` in `RESUME_MISSION` params |
| No-mission lock | OPEN FIRE + severity history + robot `emergency_lock.json` |

---

## E. API & MQTT contract

**HTTP:** `PUT /api/alerts/{id}/resolve` — OWNER FIRE only; triggers resume/unlock after commit.

**Ops:** `EMERGENCY_PAUSE`, `EMERGENCY_SELECT_SAFE`, `EMERGENCY_RETREAT`, `RESUME_MISSION`, `EMERGENCY_UNLOCK`  
**STEP_RESULT:** `EMERGENCY_PAUSED`, `MISSION_RESUMED`  
ACK detail op names match wire (`EMERGENCY_SELECT_SAFE` / `EMERGENCY_RETREAT`). ACK ≠ execution success.

---

## F. ROS 2 / Nav2

| Piece | Location |
|-------|----------|
| NavigateToPose | Existing full navigation execution |
| ComputePathToPose | `robot_agent/adapters/nav2_compute_path.py` |
| SAFE selector | `robot_agent/emergency/safe_point_selector.py` |
| KEEP_OUT | `robot_agent/emergency/keep_out.py` |
| Motion lock | `emergency_motion_lock` + `emergency_lock.json` (reload on restart) |

---

## G. Frontend

- Phase 5: `d854aa7` — emergency panel, resolve await realtime, teleop block messaging.  
- Phase 6 fix: BE wire phases `SELECTING_SAFE` / `AT_SAFE_WAITING` / `RESUMING` recognized as active.  
- SAFE excluded from patrol / MOVE_TO_POINT / DOCK pickers (Phase 1 FE + FE tests covering docks/SAFE).

---

## H. Test results (Phase 6 verification)

### Focused emergency

| Suite | PASS | FAIL | SKIP |
|-------|------|------|------|
| BE `MqttContractTest` | 5 | 0 | 0 |
| BE `EmergencyContextsTest` | 2 | 0 | 0 |
| BE `EmergencyMotionGuardTest` | 3 | 0 | 0 |
| BE `EmergencyOperationAckServiceTest` | 2 | 0 | 0 |
| BE `FireEmergencyResolveServiceTest` | 4 | 0 | 0 |
| BE `FireEmergencyResumeServiceTest` | 1 | 0 | 0 |
| BE `TeleopFastPathTest` | 21 | 0 | 0 |
| Robot emergency pause/retreat/patrol | 38 | 0 | 0 |
| Robot `test_safe_point_selector` | 4 | 0 | 0 |
| FE `emergencyState.test.ts` | 2 | 0 | 0 |

### Broader BE regression (mission/mqtt/alert/teleop slice)

`./mvnw -Dtest='**/mission/**/*Test,**/workflow/mqtt/**/*Test,**/robot/service/Teleop*Test,**/alert/**/*Test' test`  
→ **369** run, **0** fail, **164** skipped (Postgres-dependent / env). **BUILD SUCCESS**.

### FE full suite

`npm test` → **264** pass, **1** fail (`dashboardSensors.test.tsx` expects `Lần đo Workflow gần nhất`, UI shows `Lần đo môi trường gần nhất`) — **baseline / out of emergency scope**.

### Gazebo / hardware

| Item | Status |
|------|--------|
| Gazebo Scenarios A–G | **SKIPPED** (deferred) |
| Pi/VPS benchmarks | **NOT MEASURED** |
| AI-service suite | **NOT RE-RUN** (no emergency code changes there) |

---

## I. Performance

No measured samples. Do not invent latencies. Measure on target Pi/VPS when Gazebo/lab is available.

---

## J. Git changes

| Repo | Phase | Commit | Note |
|------|-------|--------|------|
| BE | 1 | `4f58fcb` | EndpointType.SAFE |
| FE | 1 | `7296198` | SAFE in studio |
| HSMIBot | 1 | `423e572` | Config SAFE |
| BE | 2 | `8236143` | Fire pause + no-mission lock |
| HSMIBot | 2 | `b1813a3` | EMERGENCY_PAUSE + checkpoint |
| BE | 3–4 | `a683ab1` | SAFE retreat + resolve/resume |
| BE | 4 notes | `3e8af4b` | Notes |
| HSMIBot | 3–4 | `eb43fdf` | Selector + retreat + resume |
| FE | 5 | `d854aa7` | Emergency FE |
| BE | report | `62a0fab` | Initial final report |
| BE | MQTT fix | `152c814` | ACK detail `EMERGENCY_SELECT_SAFE` |
| BE | 6 | *(this commit)* | Auto-retreat after SAFE_SELECTED + verification docs/tests |
| HSMIBot | 6 | *(this commit)* | accepted-flag fix + no-mission auto-retreat |
| FE | 6 | *(this commit)* | BE phase aliases |

**Out of scope (untracked, not committed):** BE `docs/backend-database-*`, `docs/performance-*`, `tools/database-catalog`, etc.  
**Push:** none.

---

## K. Risks & limitations

- Outside KEEP_OUT ≠ fire-safe.  
- Hazard cone P1 not shipped.  
- No-mission: no `gateway_command` row; retreat audit is robot-local.  
- `EMERGENCY_RETREAT` Nav2 wait can block ops handler until timeout (existing design).  
- Gazebo/hardware proof missing → do not claim absolute operational readiness.

---

## L. Demo guide (non-prod, no Gazebo)

1. Mapping: create ACTIVE `SAFE` endpoints; KEEP_OUT as needed.  
2. Config sync to robot.  
3. Start patrol P1–P5; after P1/P2 complete, inject FIRE via live-fire test path.  
4. Confirm Alert OPEN, mission PAUSED, checkpoint `legIndex=2`, `completedStops=2`.  
5. Observe SELECT ACK → RETREAT dispatch (mission path) or robot auto-retreat (`noMission`).  
6. OWNER resolve on Alert Detail.  
7. Confirm `RESUME_MISSION` or `EMERGENCY_UNLOCK`; after `MISSION_RESUMED`, `emergency` key cleared; progress continues from incomplete leg.

---

## M. Deployment & rollback (plan only)

1. BE → Robot → FE.  
2. V79 only if not applied (non-prod).  
3. Smoke: SAFE CRUD, normal patrol, fire pause, resolve, teleop blocked while OPEN FIRE, E-Stop still works.  
4. Rollback previous images; V79 additive if SAFE unused.

---

## Acceptance criteria matrix

Legend: **VERIFIED** = executed test evidence; **PARTIAL** = code + unit only; **NOT TESTED** = no execution; **FAILED** = test failed.

| # | Criterion | Status | Evidence |
|---|-----------|--------|----------|
| 1 | SAFE via endpoint table | VERIFIED | Mapping/FE SAFE tests; V79 |
| 2 | Multiple SAFE per map | PARTIAL | Schema/UI support; multi-SAFE Gazebo NOT TESTED |
| 3 | SAFE not in normal patrol | VERIFIED | FE zone picker test excludes SAFE |
| 4 | Config SAFE version to robot | PARTIAL | Phase 1 config sync code; live sync NOT TESTED this session |
| 5 | Valid FIRE triggers emergency | PARTIAL | Hook + unit; live inject NOT TESTED |
| 6 | Alert not waiting for retreat | PARTIAL | Ingest creates alert before pause; E2E NOT TESTED |
| 7 | Robot stops mission | PARTIAL | `test_emergency_pause` + engine; Nav2 live NOT TESTED |
| 8 | Nav2 goal cancelled | PARTIAL | Code path `stop_cleanly`; live NOT TESTED |
| 9 | Progress saved accurately | PARTIAL | Checkpoint contract tests; E2E NOT TESTED |
| 10 | Durable checkpoint | PARTIAL | `context_json.emergency` + unit |
| 11 | Path to SAFE via ComputePath | PARTIAL | Adapter + selector unit; Nav2 live NOT TESTED |
| 12 | KEEP_OUT filter | VERIFIED | `test_safe_point_selector` 4 PASS |
| 13 | Shortest eligible path | VERIFIED | Selector unit ranking |
| 14 | Retreat without progress change | PARTIAL | Design + unit; live NOT TESTED |
| 15 | Fallback | PARTIAL | Selector fallback list; live Scenario B NOT TESTED |
| 16 | No SAFE → stay PAUSED | PARTIAL | `RETREAT_BLOCKED` unit; live NOT TESTED |
| 17 | OWNER resolve FIRE | VERIFIED | Resolve service tests + API |
| 18 | Auto resume if gates pass | PARTIAL | Resume service unit; live NOT TESTED |
| 19 | Resume at incomplete legIndex | PARTIAL | `emergency_resume_patrol` uses `legIndex`; live NOT TESTED |
| 20 | Do not redo completed stops | PARTIAL | Checkpoint `completedStops` restore; live NOT TESTED |
| 21 | Do not skip incomplete | PARTIAL | Same |
| 22 | Cleanup only after resume success | VERIFIED | `confirmEmergencyResume` + RESULT_ACK clears lock |
| 23 | Failed resume keeps checkpoint | PARTIAL | Blocked paths keep emergency; live NOT TESTED |
| 24 | Lock cleanup by session/version | PARTIAL | Session match on unlock/resume; live NOT TESTED |
| 25 | Duplicate events idempotent | PARTIAL | Dedupe pause/resolve unit |
| 26 | Restart keeps emergency | PARTIAL | Lock file reload + OPEN alert; full Scenario F NOT TESTED |
| 27 | FIRE without mission | PARTIAL | Guard + unlock unit; auto-retreat for noMission; live NOT TESTED |
| 28 | FE realtime state | PARTIAL | Phase aliases + resolve helper; live WS NOT TESTED |
| 29 | Gazebo E2E | NOT TESTED | Explicitly skipped |
| 30 | Five core-flow regression | PARTIAL | BE mission/alert slice 369 PASS; FE 1 baseline fail; AI/voice full NOT RUN |
| 31 | 0 new tables | VERIFIED | Migration audit |
| 32 | 0 new columns | VERIFIED | Migration audit |
| 33 | AI model/threshold unchanged | VERIFIED | No AI-service emergency commits |
| 34 | No push/prod deploy/migrate | VERIFIED | Local commits only |

---

## Safety limits

- KEEP_OUT applied in selector (goal + path sampling); Nav2 costmap KEEP_OUT depends on existing map filters — consistency assumed, not Gazebo-proven.  
- Hazard cone: **NOT IMPLEMENTED**.  
- Gazebo hazard inject ≠ real fire localization.

---

*End of final report.*
