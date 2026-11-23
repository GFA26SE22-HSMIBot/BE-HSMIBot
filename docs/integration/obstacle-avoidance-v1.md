# Obstacle avoidance policy v1 (MVP)

Academic MVP for temporary obstacles, blocked patrol rooms and stuck corners.

## Robot

- After a Nav2 abort (not a Nav2 execution timeout), the Gateway waits **15 s** then retries the same goal up to **2** times.
- Final classification:
  - `PATH_BLOCKED` — robot moved ≥ 0.15 m but still cannot finish
  - `STUCK_NO_ESCAPE` — no usable pose or displacement &lt; 0.15 m
  - `NAVIGATION_EXECUTION_TIMEOUT` — unchanged (no blocked-wait)
- `PATROL_ZONE`: a `PATH_BLOCKED` / timed-out leg records `stops[].status = SKIPPED_BLOCKED` and continues; ≥1 `REACHED` → step `SUCCEEDED`; all skipped → `PATROL_ALL_BLOCKED`.
- `STUCK_NO_ESCAPE` latches Nav2; `PATH_BLOCKED` / timeout clear the latch so Backend can DOCK.

## Backend

- On Mission `FAILED` with a navigation obstacle error: create a House MissionEvent + in-app Alert.
- Unless `STUCK_NO_ESCAPE` (or the failed Mission was already `SYSTEM_RECOVERY_DOCK`): start one hidden `SYSTEM_RECOVERY_DOCK` Mission to the Active Map `CHARGER` when READY and MQTT is configured.

## Contract

- Additive optional `stops[].status`: `REACHED` | `SKIPPED_BLOCKED`.
- New STEP_RESULT errors: `PATH_BLOCKED`, `PATROL_ALL_BLOCKED`, `STUCK_NO_ESCAPE`.
