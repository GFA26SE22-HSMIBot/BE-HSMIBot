# HSMIBot Alert Engine Upgrade — Implementation Report (Phases 2–6)

**Scope:** Local/staging implementation only. No production deploy.
**Date:** 2026-11-27

## 1. Architecture before / after

**Before:** Three parallel alert channels (LiveFire → CRITICAL, Environment episode → sensor alert, LiveRecognition UNKNOWN → WARNING) with no multi-source fusion, no severity history, and no capture-time zone snapshot.

**After:** Backend `AlertEngineService` is the severity authority for FIRE_SAFETY / INTRUSION / ENVIRONMENTAL. Ingest paths call `accept(AlertObservation)`; AI fire starts at HIGH; smoke/temp fuse via correlation key + matrix; UNKNOWN is HIGH; pose history + existing Zone polygons resolve “Khu vực robot ghi nhận”.

```mermaid
sequenceDiagram
  participant AI as AI / Sensor / Face
  participant Ingest as LiveFire / Env / Recognition
  participant Pose as PoseHistoryService
  participant Zone as ZoneResolverService
  participant Eng as AlertEngineService
  participant Dist as AlertDistributionService
  participant FE as STOMP FE

  AI->>Ingest: observation
  Ingest->>Eng: accept(observation)
  Eng->>Pose: nearest(capturedAt)
  Eng->>Zone: point-in-polygon (existing Zone)
  alt new correlated incident
    Eng->>Dist: create alert + notify
    Eng->>FE: alert.created / alert.updated
  else existing OPEN incident
    Eng->>Eng: escalate severity + history
    Eng->>FE: alert.updated (same alertId)
  end
```

## 2. Business rules implemented

| Rule | Implementation |
|---|---|
| Fire severity matrix | `FireSeverityMatrix` |
| AI fire alone → HIGH | LiveFire → `AI_FIRE` |
| Smoke/temp fuse → CRITICAL | `acceptFire` + open correlation |
| Humidity/air → ENVIRONMENTAL only | Env metric routing |
| UNKNOWN → HIGH | LiveRecognition |
| No auto-resolve FIRE_SAFETY on sensor recovery | `resolveEnvironmentAlert` guard |
| No severity downgrade | `isEscalation` only upgrades |
| Cooldown does not block escalate | update path + ACTIVE sensor re-feed |

## 3–6. Workflows

- **Alert Engine:** validate → pose → zone → find OPEN by `(house, FIRE_SAFETY, correlationKey)` → create or escalate → severity history → STOMP.
- **Fire Safety:** AI and/or smoke/temp; matrix; location snapshot frozen at first detect.
- **UNKNOWN:** INTRUSION HIGH; patrol unchanged; evidence pipeline unchanged.
- **Environmental:** humidity/air stay ENVIRONMENTAL; smoke/temp enter FIRE_SAFETY.

## 7–10. Zone / pose / snapshot / overlap

- Reuses existing `Zone`, `Zone Name`, polygon, `MapGeometry`, Active Map. **No NAMED_AREA. No new Zone table/UI.**
- Pose ring buffer per robot from MQTT telemetry (`PoseHistoryService`).
- Snapshot fields on `alert` (zone name, map, pose, locationStatus/source).
- Overlap rule: **smallest polygon area**, then lowest `zoneId` (deterministic).

## 11–12. Escalation / cooldown

- Escalation always updates same `alertId` and emits `alert.updated`.
- Notification cooldown may suppress *new* creates; evidence still attaches / escalates.
- Observation idempotency via `alert_observation.observation_key`.

## 13. Files created / edited (primary)

**Created:** `alert/engine/*`, `V78__alert_engine_correlation.sql`, severity history / observation entities+repos, unit tests, this report.

**Edited:** `LiveFireIngestService`, `LiveRecognitionIngestService`, `EnvironmentMonitoringService`, `RobotTelemetryService`, `Alert`, `AlertResponse`, `AlertLocationResponse`, `AlertDistributionService`, `AlertService`, `HouseRealtimePublisher`, `application.properties`, FE `alertApi.ts`, `IncidentsPage.tsx`, `SlamCanvas.tsx`, `SlamStudioPage.tsx`, `AppLayout.tsx`.

## 14. Database migration

`V78__alert_engine_correlation.sql` — nullable engine columns on `alert`; `alert_severity_history`; `alert_observation`. Backward compatible; legacy rows keep null location.

## 15–17. Contracts

- **REST AlertResponse:** +category, zoneNameSnapshot, locationStatus, positions, first/lastDetectedAt, severityHistory.
- **MQTT:** unchanged payload; pose history derived from existing telemetry.
- **STOMP:** `alert.updated` with alertId, severity, previous/new, reason, location fields.

### Location from telemetry

MQTT telemetry records the pose in the existing in-memory history before queuing database work.
The sample time comes from the telemetry send time and the robot's reported pose age.
Person, intrusion and fire alerts look up the pose at the observation time and use the existing
zone polygons on the active map. Alert delivery proceeds while any missing location is resolved.
Pending alerts check for newly received telemetry even during a mission. An idle, online robot
can also receive one fallback request at a time. During mission preparation, alerts may
join the scan match already in progress. Pending observations covered by the same verified
stationary result can share it. A location update refreshes the incident and its
notification snapshots.

The same location history stores the confirmed zone for each usable telemetry pose. A different
zone needs two consecutive samples. Between zones, the previous label can be held for up to two
seconds while the pose is within 0.05 m of that zone. Outside this transition the current zone
is unknown. Loss of localization, a new robot boot, or a changed map identity clears the location
history. The current label is exposed by robot status and mission route status. The existing
robot.current_zone_id changes only when its value changes. These rules apply to zone labels and
leave the navigation polygons and policies intact.

## 18–19. Configuration

**Active (staging defaults):**

```
app.alert.engine.enabled=true
app.alert.engine.correlation-window=PT120S
app.alert.engine.sensor-max-age=PT30S
app.alert.engine.pose-max-age=PT5S
app.alert.engine.max-pose-interpolation-gap=PT2S
app.alert.engine.correlation-distance-m=2.0
app.alert.engine.pose-history-capacity=256
app.alert.engine.pose-history-retention=PT60S
```

Fire cooldown PT120S / UNKNOWN PT60S / house sensor thresholds / LIVE_FIRE_FIRE_CONFIRM_HITS=1 **unchanged**.

## 20. TC01–66 results

| Range | Result |
|---|---|
| Matrix unit (TC01–07 core) | **PASS** (`FireSeverityMatrixTest`) |
| Pose capture-time (TC28) | **PASS** (`PoseHistoryServiceTest`) |
| Zone overlap / name (TC25, TC51) | **PASS** (`ZoneResolverOverlapTest`) |
| Snapshot rename (TC49) | **PASS** (`AlertLocationResponseTest`) |
| Fire cooldown key isolation | **PASS** (`LiveFireCooldownKeyTest`) |
| Env monitoring regression | **PASS** with `app.alert.engine.enabled=false` in `application-test.properties` |
| Remaining TC08–66 E2E / Gazebo / full FE | **NOT RUN** (require staging robot + AI + UI harness) |

**Fixes during implementation:**
- Circular dependency: `ObjectProvider<AlertEngineService>` in `EnvironmentMonitoringService`.
- Test profile keeps engine **off** so legacy per-metric env alerts remain covered; staging/local default is **on**.
- Alert `dedupeKey` reuses caller observation keys (`environment:…`, `live-fire-event:…`) without `engine:` prefix.

## 21–22. Regression / benchmark

- BE compile: OK.
- Env integration tests: OK.
- Benchmarks before/after: **NOT RUN** (no production traffic capture in this session).

## 23–24. Issues found / open

1. Capture timestamp quality still depends on AI/robot metadata; if missing, alert still fires with `locationStatus=UNKNOWN`.
2. Map marker filter prefers `location.mapId`; alerts without pose are intentionally unmarked.
3. Full TC matrix E2E and production cutover require explicit confirmation.
4. Feature flag `app.alert.engine.enabled=false` restores legacy distribute paths.

## 25. Demo guide (local/staging)

1. Apply Flyway V78; start BE with engine enabled.
2. Ensure Active Map has named Zones (existing UI).
3. AI fire → expect HIGH + zone name in notification/FE.
4. Smoke breach same zone → same alertId CRITICAL + severity history.
5. UNKNOWN → HIGH; robot continues patrol.
6. Map Studio shows diamond markers for OPEN alerts with pose.

## 26–27. Production deploy / rollback

**Do not deploy production without sign-off.**

Rollback: set `ALERT_ENGINE_ENABLED=false`; optional Flyway undo of V78 columns (nullable — safe to leave); FE remains backward compatible with missing fields.
