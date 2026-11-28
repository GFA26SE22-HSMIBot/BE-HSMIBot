# Emergency Response — Phase 1 Report  
**EndpointType.SAFE** (no emergency pause/retreat/resume)

**Date:** 2026-11-28  
**Branches:** `feat/endpoint-type-safe` on BE-HSMIBot, FE-Web-HSMIBot, HSMIBot  
**Status:** Implementation complete locally — **awaiting owner review**.  
**Not done:** push, deploy, production Flyway apply.

---

## 1. Scope delivered

- `EndpointType.SAFE` on existing `endpoint` table  
- Flyway **V79** CHECK-only (verified V79 free; head was V78)  
- Mapping CRUD / OpenAPI / import accept SAFE  
- Config sync OpenAPI + robot parser accept SAFE  
- SAFE forbidden as zone member and MOVE_TO_POINT / DOCK mission target  
- FE type, markers, zone candidates, workflow destination pickers  
- Tests for SAFE management + regression of existing mapping suite  

**Out of scope (Phase 2+):** emergency pause, checkpoint, retreat, resume, ComputePathToPose selector.

---

## 2. Files changed

### BE-HSMIBot
| File | Change |
|------|--------|
| `src/main/resources/db/migration/V79__endpoint_type_safe.sql` | **Add** — DROP `ck_endpoint_type_v32`, ADD `ck_endpoint_type_v79` with SAFE |
| `mapping/entity/EndpointType.java` | Add `SAFE` + helpers |
| `mapping/dto/MappingDtos.java` | OpenAPI allowableValues include SAFE |
| `configsync/api/ConfigurationSnapshot.java` | Endpoint.type allows SAFE |
| `mapping/service/MapImportParser.java` | Error text includes SAFE |
| `mapping/service/ZoneEndpointResolver.java` | Exclude SAFE from patrol stops |
| `mapping/service/MappingService.java` | Reject SAFE in `setZoneEndpoints`; reject type→SAFE while in zone |
| `mission/route/MissionRoutePlanner.java` | Reject SAFE for MOVE_TO_POINT / DOCK |
| `mission/execution/MoveToPointHandler.java` | Reject SAFE at dispatch |
| `workflow/service/WorkflowService.java` | Reject SAFE in MOVE_TO_POINT validation |
| `src/test/.../MappingIntegrationTest.java` | New SAFE test + existing suite green |

### FE-Web-HSMIBot
| File | Change |
|------|--------|
| `web/src/services/mappingApi.ts` | `EndpointType` includes `'SAFE'` |
| `web/src/features/patrol/zoneEndpointCandidates.ts` | `STANDALONE_TYPES` += SAFE |
| `web/src/features/mapping/components/RealisticMappingSidebar.tsx` | Option + badge + default name |
| `web/src/features/mapping/components/ClassroomHumanCanvasLayer.tsx` | Distinct SAFE marker color |
| `web/src/features/patrol/pages/WorkflowPanels.tsx` | MOVE_TO_POINT list excludes SAFE |
| `web/src/features/patrol/pages/WorkflowEditorPage.tsx` | Same |
| `web/test/zoneEndpointCandidates.test.ts` | SAFE never offered to zone |

### HSMIBot
| File | Change |
|------|--------|
| `ros2_ws/src/robot_agent/robot_agent/configuration.py` | Accept type `SAFE` in config sync |
| `ros2_ws/src/robot_mqtt_gateway/test/test_config_sync.py` | `test_safe_endpoint_type_is_accepted_in_configuration_sync` |

### Docs (untracked / local)
| File | Note |
|------|------|
| `docs/EMERGENCY_RESPONSE_PHASE0_*.md` | Prior design |
| `docs/EMERGENCY_RESPONSE_PHASE1_REPORT.md` | This report |

---

## 3. Migration diff (V79)

```sql
ALTER TABLE endpoint DROP CONSTRAINT IF EXISTS ck_endpoint_type_v32;
ALTER TABLE endpoint
    ADD CONSTRAINT ck_endpoint_type_v79
    CHECK (endpoint_type IN ('WAYPOINT', 'CHARGER', 'PARK', 'SAFE'));
```

- **0 new tables**  
- **0 new columns**  
- Schema before: CHECK `WAYPOINT|CHARGER|PARK`  
- Schema after: CHECK `WAYPOINT|CHARGER|PARK|SAFE`  

---

## 4. EndpointType usage audit (Phase 1 hardening)

| Location | Filtering / behavior |
|----------|----------------------|
| `ZoneEndpointResolver` | ACTIVE and **not SAFE** |
| `MappingService.setZoneEndpoints` | Reject SAFE → `SAFE_ENDPOINT_NOT_ASSIGNABLE_TO_ZONE` |
| `MappingService.updateEndpoint` | Reject →SAFE while `zoneId` set |
| `MissionRoutePlanner` MOVE_TO_POINT | Reject SAFE → `SAFE_ENDPOINT_NOT_MISSION_TARGET` |
| `MissionRoutePlanner` DOCK | Reject SAFE |
| `MissionRoutePlanner` PATROL_ZONE | Via resolver (SAFE excluded) |
| `MoveToPointHandler` | Reject SAFE at command build |
| `WorkflowService` MOVE_TO_POINT | Reject SAFE |
| `DOCK` / `NavigationObstacleRecoveryService` | Still CHARGER/PARK only |
| `ConfigurationDocuments` | **Still emits SAFE** in snapshot (required) |
| Mapping list/CRUD APIs | SAFE allowed |
| FE `STANDALONE_TYPES` | SAFE excluded from zone candidates |
| FE workflow destination | SAFE excluded from MOVE_TO_POINT |
| Robot config sync | SAFE accepted into WorldModel (cache for later retreat) |

WAYPOINT / CHARGER / PARK behavior unchanged.

---

## 5. API request/response (SAFE)

**Create (existing API):**
```http
POST /api/maps/{mapId}/endpoints
{ "name": "Điểm trú 1", "endpointType": "SAFE", "frameId": "map", "x": 1.0, "y": 2.0, "yaw": 0.0 }
```

**Response `EndpointView`:** `endpointType: "SAFE"`, same fields as other endpoints.

**Zone assign (rejected):**
```http
PUT /api/maps/{mapId}/zones/{zoneId}/endpoints
{ "endpointIds": [<safeEndpointId>] }
→ 409 SAFE_ENDPOINT_NOT_ASSIGNABLE_TO_ZONE
```

---

## 6. Configuration Sync payload

`configuration.endpoints[]` entries may include `"type": "SAFE"` with `enabled` derived from `status == ACTIVE`.  
`map.configuration_version` still bumps on SAFE CRUD → robot invalidates/reapplies via existing sync (no Postgres cache table).

Robot: `AppliedConfiguration` stores SAFE in WorldModel; Phase 3 will select among them. Patrol execution continues to use Backend-authored waypoint lists (SAFE never included when filters above hold).

---

## 7. Test results

| Suite | Result |
|-------|--------|
| `MappingIntegrationTest` (25 tests, includes new SAFE test) | **PASS** |
| `ConfigurationContractTest` | **PASS** |
| FE `zoneEndpointCandidates.test.ts` (7) | **PASS** |
| FE `tsc --noEmit` | **PASS** |
| Robot `test_safe_endpoint_type_is_accepted_in_configuration_sync` | **PASS** |
| Full FE `npm test` | 1 failure in `dashboardSensors.test.tsx` — **pre-existing / unrelated** to SAFE (copy expects “Lần đo Workflow gần nhất”) |

---

## 8. Git hygiene notes

- Phase 1 branched from `origin/main` as `feat/endpoint-type-safe`.  
- Stashed prior WIP: BE `wip-robot-writer-consistency-before-phase1-safe`; HSMIBot `wip-mode-manager-before-phase1`.  
- Untracked robot-writer test sources that broke compile were moved aside to `/home/hau/Documents/SEP490/.wip-aside-robot-writer/` (not deleted). Restore when returning to that PR.  
- **No push / no prod migrate.**

---

## 9. Remaining / known gaps (not Phase 1 bugs)

1. Production DB still on V78 until you approve migrate.  
2. Endpoint groups can still include SAFE (not forbidden in MVP); say if we should block.  
3. Robot WorldModel does not yet implement Safe Point *selection* (Phase 3).  
4. No emergency MQTT / pause / checkpoint (Phase 2).  
5. Restore robot-writer WIP before continuing that performance PR.

---

## 10. Review gate

Please review Phase 1. After approval:

- Commit on the three `feat/endpoint-type-safe` branches (on request)  
- Optional: apply V79 on non-prod first  
- Then Phase 2 (pause + `context_json.emergency` + gateway_command)

**Stopped for your Phase 1 review — not starting Phase 2.**
