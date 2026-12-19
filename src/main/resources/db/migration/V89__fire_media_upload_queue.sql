CREATE TABLE fire_media_upload_queue (
    media_id BIGINT PRIMARY KEY REFERENCES media(media_id) ON DELETE CASCADE,
    robot_id BIGINT NOT NULL,
    event_key VARCHAR(128) NOT NULL,
    content_type VARCHAR(100) NOT NULL,
    payload BYTEA NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    available_at TIMESTAMP NOT NULL,
    lease_until TIMESTAMP,
    last_error VARCHAR(500)
);
CREATE INDEX idx_fire_media_upload_due ON fire_media_upload_queue (available_at, lease_until);
