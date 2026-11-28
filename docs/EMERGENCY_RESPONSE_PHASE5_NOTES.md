# Emergency Response — Phase 5 FE Notes (FE-Web-HSMIBot)

**Branch:** `feat/endpoint-type-safe`  
**Date:** 2026-11-28  
**Scope:** Frontend realtime emergency status, FIRE resolve UX, teleop/mission lock — no BE changes in this pass.

## FE files touched

| Path | Change |
|------|--------|
| `web/src/features/emergency/emergencyState.ts` | Types, `context_json.emergency` parse, VI/EN phase labels, checkpoint 2/5, teleop lock helper |
| `web/src/features/emergency/resolveFireAlert.ts` | `PUT /api/alerts/{id}/resolve` + STOMP/REST wait; fallback `markAlertRead` if 404/405/501 |
| `web/src/features/emergency/useHouseEmergency.ts` | House-level emergency rehydrate on STOMP `mission.*` / `alert.*` + `REALTIME_RESYNC` |
| `web/src/features/emergency/EmergencyStatusPanel.tsx` | Shared banner: phase, held progress, SAFE, resume block reason |
| `web/src/services/alertApi.ts` | `resolveAlert()` |
| `web/src/services/missionApi.ts` | `MissionExecutionView.context` from `/execution` |
| `web/src/layouts/MainLayout/AppLayout.tsx` | Real FIRE resolve + confirm; `resolved` = `RESOLVED` not `readAt` |
| `web/src/layouts/MainLayout/NotificationsDrawer.tsx` | FIRE button copy → “Đã xử lý sự cố” |
| `web/src/features/incidents/pages/IncidentsPage.tsx` | Owner resolve modal action + emergency strip |
| `web/src/features/patrol/pages/MissionCoordinationPage.tsx` | Mission detail emergency UX; block start/quick nav; fire vs manual PAUSED |
| `web/src/features/camera/pages/LiveTeleopVoicePage.tsx` | Teleop lock + emergency strip |
| `web/src/features/mapping/pages/MappingStudioPage.tsx` | Teleop lock during emergency |
| `web/test/emergencyState.test.ts` | Unit tests for parser/progress/guards |

**Unchanged (verified):** `zoneEndpointCandidates.ts` / Workflow editor already exclude `SAFE` from patrol / MOVE_TO_POINT / DOCK pickers (Phase 1).

## BE dependency

- **Required for full resolve flow:** `PUT /api/alerts/{id}/resolve` (OWNER, FIRE_SAFETY, after-commit resume). Until present, FE falls back to `markAlertRead` and shows “waiting for realtime” — **does not** assume robot resumed.
- **Emergency payload:** `GET /api/missions/{id}/execution` → `context` string includes `emergency` object (Phase 2+ fields).

## How to verify in UI

1. Trigger FIRE on a running patrol → Mission Coordination shows rose **Dừng khẩn cấp PCCC**, held progress **2/5** when BE checkpoint present; house banner on mission tab.
2. Camera / Mapping Studio → Teleop disabled with rose reason; **E-Stop** still works on pad.
3. Incidents → open FIRE alert → emergency strip if linked mission; OWNER **Đã xử lý sự cố & kiểm tra khu vực** → confirm → toast; if BE resolve missing, fallback read + realtime wait message.
4. Refresh page → `REALTIME_RESYNC` + `useHouseEmergency` rehydrate alert + mission emergency without duplicate STOMP subscriptions (layout owns one client).
5. PAUSED mission **without** `context_json.emergency` → grey note “tạm dừng thủ công … chưa hỗ trợ” (not fire pause).

## Gaps / follow-ups

- BE `PUT /api/alerts/{id}/resolve` not in tree at Phase 5 implementation time — enable to drop read fallback.
- Retreat phases (`RETREATING`, `AT_SAFE_POINT`) UI-ready; need Phase 3 BE fields on `emergency`.
- Mission list row badge does not fetch per-row `context` (detail + house banner only).
- No dedicated robot monitoring strip on Dashboard yet (mission + incidents + teleop covered).