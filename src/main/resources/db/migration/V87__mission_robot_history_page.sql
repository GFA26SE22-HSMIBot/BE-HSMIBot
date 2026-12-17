-- Matches robot-filtered mission history and the pagination tie-breaker.
CREATE INDEX ix_mission_robot_created_id
    ON mission (robot_id, created_at DESC, mission_id DESC);
