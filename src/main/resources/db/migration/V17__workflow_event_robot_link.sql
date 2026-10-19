ALTER TABLE mission_event ADD COLUMN IF NOT EXISTS robot_id bigint REFERENCES robot(robot_id);
CREATE INDEX IF NOT EXISTS ix_mission_event_robot ON mission_event(robot_id, occurred_at);
