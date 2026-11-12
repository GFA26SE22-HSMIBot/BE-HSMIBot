CREATE TABLE face_gallery_sync_ack (
    robot_id BIGINT PRIMARY KEY REFERENCES robot(robot_id) ON DELETE CASCADE,
    house_id BIGINT NOT NULL,
    gallery_version VARCHAR(64) NOT NULL,
    state VARCHAR(20) NOT NULL CHECK (state IN ('IMAGES_READY','READY','ERROR')),
    image_count INTEGER NOT NULL CHECK (image_count BETWEEN 0 AND 500),
    model_fingerprint VARCHAR(64),
    error_code VARCHAR(40),
    reported_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CHECK (state <> 'READY' OR model_fingerprint IS NOT NULL)
);
