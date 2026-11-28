# Emergency response — Phase 3 notes

Safe-point selection and emergency retreat (ops channel, no mission progress).

## Robot (HSMIBot)

| File | Change |
|------|--------|
| `robot_agent/emergency/keep_out.py` | KEEP_OUT goal + path segment checks |
| `robot_agent/emergency/safe_point_selector.py` | Rank ACTIVE `SAFE` by path length, then `endpoint_id` |
| `robot_agent/adapters/nav2_compute_path.py` | Nav2 `ComputePathToPose` client |
| `robot_mqtt_gateway/full_protocol.py` | `EMERGENCY_SELECT_SAFE`, `EMERGENCY_RETREAT`, ACK `detail` |
| `robot_mqtt_gateway/full_engine.py` | Ops handlers; auto-select after `EMERGENCY_PAUSE` |
| `robot_mqtt_gateway/full_ros.py` | Select + retreat Nav2; emergency-only motion |
| `robot_mqtt_gateway/localization.py` | `pose_xyyaw()` for planner start |
| `robot_agent/test/test_safe_point_selector.py` | Path length, KEEP_OUT, fallback |
| `robot_mqtt_gateway/test/test_emergency_retreat.py` | Wire contract + engine select |

## Backend (minimal)

| File | Change |
|------|--------|
| `mission/emergency/EmergencyOperationAckService.java` | Merge ACK `detail` → `context_json.emergency` |
| `mission/emergency/FireEmergencyRetreatService.java` | Publish `EMERGENCY_SELECT_SAFE` after pause confirm |
| `mission/execution/MissionExecutionService.java` | Hook pause confirm → retreat service |
| `navigation/LocalizationService.java` | Forward emergency ACKs |
| `workflow/mqtt/MqttContract.java` | Ops allowlist + ACK `detail` validation |

No DB migrations.

## Tests

```bash
# Robot selector unit tests
cd HSMIBot/ros2_ws/src/robot_agent && python -m pytest test/test_safe_point_selector.py -q

# Gateway emergency Phase 2+3 contract
cd HSMIBot/ros2_ws/src/robot_mqtt_gateway && python -m pytest test/test_emergency_pause.py test/test_emergency_retreat.py -q

# Backend (subset)
cd BE-HSMIBot && ./mvnw -q test -Dtest=MqttContractTest,LocalizationServiceTest
```

## Flow

1. `EMERGENCY_PAUSE` → lock + checkpoint (`STEP_RESULT` `EMERGENCY_PAUSED`).
2. Robot auto-runs `ComputePathToPose` ranking; BE may send `EMERGENCY_SELECT_SAFE` for ACK/detail.
3. `RETREAT_BLOCKED` when no eligible SAFE (fail-closed).
4. `EMERGENCY_RETREAT` → `NavigateToPose` to chosen SAFE (not a workflow step).
5. BE stores `selectedSafeEndpointId` via `EmergencyContexts` merge helpers.

## Gaps

- Phase 4 `RESUME_MISSION` after OWNER resolve (committed).
- Auto `EMERGENCY_RETREAT` after `SAFE_SELECTED` ACK: wired in Phase 6 via `EmergencyOperationAckService` → `FireEmergencyRetreatService.publishRetreat`.
- Pi integration test with live `/full/compute_path_to_pose` action server.
- MQTT schema copies in `HSMIBot/docs/contracts` — align with `full_protocol` when publishing contract bundles.