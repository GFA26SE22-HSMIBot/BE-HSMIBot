# Emergency Response — Phase 4 Notes

## Scope

- `PUT /api/alerts/{id}/resolve` — OWNER only, FIRE alerts only.
- Sets `Alert.status=RESOLVED` and `resolved_at`.
- Triggers `FireEmergencyResolveService` → `FireEmergencyResumeService` (idempotent duplicate resolve).
- **No new tables/columns**; `context_json.emergency` cleared only in `confirmEmergencyResume` after robot `MISSION_RESUMED` STEP_RESULT + RESULT_ACK path.

## Resume gate

1. Resolved alert must be FIRE (`FIRE_DETECTED` / `hasAiFire` / `FIRE_SAFETY`).
2. No other OPEN/ACKNOWLEDGED FIRE for same `robotId` + `houseId`.
3. PAUSED mission with active `emergency` and checkpoint (or Phase 3 `AT_SAFE_WAITING`).
4. Phase 3 `RETREATING` / `SELECTING_SAFE`: record `resolveIntent` only (no `RESUME_MISSION` while retreat active).

## MQTT

| Direction | Message |
|-----------|---------|
| BE → Robot | `OPERATION RESUME_MISSION` (checkpoint, sessionId, commandId) |
| BE → Robot | `OPERATION EMERGENCY_UNLOCK` (no-mission) |
| Robot → BE | `STEP_RESULT` `output.action=MISSION_RESUMED` |
| BE → Robot | `RESULT_ACK` → robot clears `emergency_lock.json` and reopens journal `IN_FLIGHT` |

## Robot

- `emergency_resume_patrol` restores `legIndex` / `completedStops`; does not restart from P1.
- `emergency_lock.json` removed only after `RESULT_ACK` for `MISSION_RESUMED`.

## Tests (BE)

- `FireEmergencyResolveServiceTest` / `FireEmergencyResumeServiceTest` — OWNER gate, dedupe resolve, OPEN fire blocks resume, checkpoint preserved.
- `MqttContractTest` — `MISSION_RESUMED` output shape.

## Gaps / follow-ups

- Full integration MQTT + postgres resume E2E not in this slice (MQTT disabled in unit tests).
- MOVE_TO_POINT-only pause resume: robot returns `EMERGENCY_RESUME_UNSUPPORTED` today.
- Phase 5 FE: consume `alert.resolved`, `emergency.*` STOMP events.