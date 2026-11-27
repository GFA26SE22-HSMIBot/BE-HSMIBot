# RCA + Fix: Duplicate fire alerts & missing evidence (2026-11-27)

## A. Root Cause Analysis (evidence from production DB)

Queried Supabase via VPS on 2026-11-27 for house **10**, robot **9**.

### Three alerts compared

| Local (GMT+7) | UTC created | Alert ID | Episode ID | Event ID | Frame | Conf | Media JPEG | Upload |
|---|---|---|---|---|---|---|---|---|
| 15:29:26 | 08:29:26.529 | **1115** | `ep-ff01adf38ecf` | 246 | 00004002 | 0.851 | 1985 (18061 B) | AVAILABLE |
| 15:29:27 | 08:29:27.860 | **1116** | `ep-57c08075a1bb` | 247 | 00004003 | 0.844 | 1987 (22564 B) | AVAILABLE |
| 15:29:43 | 08:29:43.323 | **1117** | `ep-c81008adca17` | 248 | 00004005 | 0.823 | 1989 (18663 B) | AVAILABLE |

Additional facts:

- CapturedAt for #1117 JPEG = **08:29:29.309**; BE created_at = **08:29:43** (~14s queue/HTTP delay).
- Cooldown keys were **episode-scoped**:
  - `live-fire:9:fire:ep-ff01adf38ecf`
  - `live-fire:9:fire:ep-57c08075a1bb`
  - `live-fire:9:fire:ep-c81008adca17`
- Flyway on production tops at **V77** — Alert Engine V78 columns (`category`, `correlation_key`, …) **not present**. Runtime used legacy LiveFire → `distributeEnvironmentAlert` with **CRITICAL**.
- Each event had distinct `event_key` / `episode_id` → AI sent **three different observations**, not one HTTP retry.
- Evidence rows + storage objects exist for **all three** alerts (JPEG + async MP4).

### Answers to investigation questions

1. **Same episodeId?** No — three different episode IDs.
2. **Three AI events?** Yes — events 246/247/248.
3. **Backend processed one event thrice?** No — three event_keys.
4. **Cooldown value?** `PT120S` (cooldown_until = created + 2 min).
5. **Where applied?** Backend notification cooldown (`app.fire.live.alert-cooldown`). AI also has per-episode `evidence_interval_sec=60` but **new episodes are not blocked**.
6. **Cooldown key construction (before fix):** `live-fire:{robotId}:fire:{episodeId}`.
7. **Why 26 & 27 not deduped?** Different episodeIds → different cooldown buckets; 120s never applied across them.
8. **Why 43 created again?** Third episode after look-away / IoU miss (`cluster_iou=0.3`, `resolve_sec≈8`); new episode → new cooldown key → new alert.
9–12. **#1117 missing image?** JPEG **was** captured, uploaded, AVAILABLE, linked via `alert_evidence`. Storage object exists. Not an AI/Backend upload miss.
13. **FE?** Card thumbnail resolver cached `'NONE'` when evidence was still `PENDING`, then **never retried** after AVAILABLE — FE display bug.

### Confirmed vs incomplete

**Confirmed:** episode-scoped cooldown + AI episode churn caused duplicate alerts; FE NONE-cache caused missing thumb despite AVAILABLE media.

**Incomplete:** Docker AI container had no retained stdout for that minute (`docker logs` empty for window) — episode IoU decision inferred from code + distinct episode IDs, not from that second’s log line.

## B. Before / After

**Before:** AI episodeId change ⇒ new Backend cooldown bucket ⇒ new Alert + notification. FE cached permanent NONE for PENDING JPEG.

**After:**

1. Backend correlates OPEN/ACK `FIRE_DETECTED` for same house+robot within `app.fire.live.incident-correlation-window` (default PT10M), attaches evidence, **no new alert**.
2. Notification cooldown key is robot-incident scoped: `live-fire:{robotId}:fire-incident`.
3. Cooldown-suppressed distribute still **links evidence**.
4. FE does not permanent-cache NONE; polls media until AVAILABLE.

## C. Files

- `LiveFireIngestService.java` — correlate + notify key
- `AlertRepository.java` — `findOpenFireForRobot`
- `AlertDistributionService.java` — evidence on cooldown suppress
- `AlertEngineService.java` — robot open-fire fallback
- `application.properties` — fire live config
- `IncidentsPage.tsx` — thumbnail retry
- Tests: `LiveFireCooldownKeyTest.java`
- This report

## D. Verification

| ID | Result |
|---|---|
| LiveFireCooldownKeyTest | RUN with suite |
| Matrix / pose / zone unit tests | RUN with suite |
| EnvironmentMonitoringIntegrationTest | RUN with suite (engine off in test profile) |
| DUP01–15 / EVD01–20 E2E on robot | **NOT RUN** until BE/FE staging deploy |
| Historical merge of 1115/1116/1117 | **Not performed** (no history rewrite) |

## E. Deploy / rollback

1. Deploy BE with correlation fix (works **without** V78).
2. Deploy FE thumbnail fix.
3. Optional later: apply V78 Alert Engine migration for severity matrix / zone snapshot.
4. Rollback: revert BE to previous jar; set behavior back to episode cooldown only. FE revert restores old NONE cache bug only.

**Do not production-deploy until explicitly confirmed.**
