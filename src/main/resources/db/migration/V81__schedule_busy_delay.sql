ALTER TABLE schedule ADD COLUMN busy_delay_seconds integer NOT NULL DEFAULT 0
    CHECK (busy_delay_seconds BETWEEN 0 AND 300);

CREATE INDEX ix_mission_schedule_duration ON mission(robot_id, workflow_id, completed_at DESC, mission_id DESC)
    WHERE status = 'COMPLETED' AND started_at IS NOT NULL AND completed_at > started_at;
