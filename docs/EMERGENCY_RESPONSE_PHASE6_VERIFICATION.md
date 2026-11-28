# Emergency Response — Phase 6 Verification (no Gazebo)

**Date:** 2026-11-28  
**Scope:** Final verification without Gazebo E2E (deferred by product request).  
**Branch:** `feat/endpoint-type-safe`

## Fixes applied during verification

| Issue | Evidence | Fix |
|-------|----------|-----|
| Robot `OPERATION_ACK.accepted` always forced `True` after emergency SELECT/RETREAT | `full_engine._operation` overwrote branch-local `accepted` | Initialize `accepted=True`; remove trailing overwrite |
| Mission path never auto-dispatched `EMERGENCY_RETREAT` after `SAFE_SELECTED` | `publishRetreat` unused; selector ACK only merged JSON | `EmergencyOperationAckService` → `FireEmergencyRetreatService.publishRetreat` |
| FE did not treat BE wire phases as active | `SELECTING_SAFE` / `AT_SAFE_WAITING` / `RESUMING` missing from `ACTIVE_PHASES` | Aliases + labels in `emergencyState.ts` |
| No-mission retreat required BE ops that need `mission_step` | Schema lock | Robot auto-retreat after local SAFE select when `params.noMission=true` |

## Contract audit (producer → consumer)

| Wire name | BE producer | Robot consumer | FE |
|-----------|-------------|----------------|----|
| `EMERGENCY_PAUSE` | `FireEmergencyPauseService` / `LocalizationService.publish` | `FullEngine._emergency_pause` | status via mission context |
| `EMERGENCY_PAUSED` STEP_RESULT | `MqttCommandService` → `confirmEmergencyPause` | `journal.result` output.action | checkpoint panel |
| `EMERGENCY_SELECT_SAFE` | `FireEmergencyRetreatService.afterPauseConfirmed` | `_emergency_select_safe` | phase labels |
| `EMERGENCY_RETREAT` | `publishRetreat` after SAFE_SELECTED ACK | `_emergency_retreat` | retreat / AT_SAFE |
| `RESUME_MISSION` | `FireEmergencyResumeService` | `_emergency_resume` | RESUMING |
| `MISSION_RESUMED` STEP_RESULT | `confirmEmergencyResume` clears `emergency` key | STEP_RESULT + RESULT_ACK clears lock | cleared when context gone |
| `EMERGENCY_UNLOCK` | no-mission resolve path | `_emergency_unlock` | unlock realtime |
| ACK detail op | `MqttContract.emergencyOperationDetail` uses `EMERGENCY_SELECT_SAFE` | `full_protocol` same | n/a |

## No-mission blocker status

| Question | Result |
|----------|--------|
| BE detects active emergency without Mission? | **Yes** — `EmergencyMotionGuard.motionLocked` = OPEN/ACK FIRE via `findOpenFireEmergencyByRobotId` (+ PAUSED/RUNNING mission statuses) |
| Survives BE restart? | **Yes** — durable `alert` row + `alert_severity_history` `source_type=EMERGENCY_SESSION` |
| Robot restart keeps lock? | **Yes** — `emergency_lock.json` reload sets `emergency_motion_lock` |
| OWNER resolve unlocks without fake Mission? | **Yes** — `EMERGENCY_UNLOCK` + no `RESUME_MISSION` when no PAUSED mission |
| Fake mission/checkpoint? | **No** |
| Remaining limitation | No `gateway_command` without `mission_step`; retreat progress not mirrored in BE context for no-mission (robot-local only) |

## Database

- Migrations after Phase 1: **V79 CHECK-only** (`SAFE` in `ck_endpoint_type_v79`).
- Grep of migrations: **0** hits for `map_safe_point`, `emergency_session`, `mission_checkpoint`, `pause_reason`.
- New tables/columns for emergency Phases 2–6: **0**.

## Gazebo

**SKIPPED** — explicitly deferred. Scenarios A–G remain **NOT TESTED** on Fortress/Nav2 stack.

## Test commands executed

```bash
# BE focused
./mvnw -Dtest=MqttContractTest,EmergencyContextsTest,EmergencyMotionGuardTest,EmergencyOperationAckServiceTest,FireEmergencyResolveServiceTest,FireEmergencyResumeServiceTest,TeleopFastPathTest test

# Robot
PYTHONPATH=ros2_ws/src/robot_mqtt_gateway:ros2_ws/src/robot_agent \
  python3 -m pytest ros2_ws/src/robot_mqtt_gateway/test/test_emergency_pause.py \
  ros2_ws/src/robot_mqtt_gateway/test/test_emergency_retreat.py \
  ros2_ws/src/robot_mqtt_gateway/test/test_patrol.py \
  ros2_ws/src/robot_agent/test/test_safe_point_selector.py -q

# FE
node --import tsx --test test/emergencyState.test.ts
```

Focused emergency results: **PASS** (see FINAL report for counts).  
FE full `npm test`: **264 pass / 1 fail** — `dashboardSensors.test.tsx` baseline copy mismatch (`Lần đo Workflow` vs `Lần đo môi trường`); **not** introduced by emergency changes.

## Performance

**NOT MEASURED** — no Pi/VPS lab run in this session. No fabricated latencies.

## Hazard cone P1

**NOT IMPLEMENTED** — P0 KEEP_OUT only (unit-tested in `test_safe_point_selector.py`).
