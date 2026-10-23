CREATE TABLE IF NOT EXISTS map_storage_cleanup (
    cleanup_id BIGSERIAL PRIMARY KEY,
    bundle_key VARCHAR(255) NOT NULL UNIQUE,
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP NOT NULL,
    last_error VARCHAR(500),
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    CONSTRAINT ck_map_storage_cleanup_status CHECK (status IN ('PENDING','COMPLETED')),
    CONSTRAINT ck_map_storage_cleanup_attempts CHECK (attempts >= 0)
);
CREATE INDEX IF NOT EXISTS ix_map_storage_cleanup_pending ON map_storage_cleanup(status, next_attempt_at);
CREATE INDEX IF NOT EXISTS ix_mission_robot_status ON mission(robot_id, status);
