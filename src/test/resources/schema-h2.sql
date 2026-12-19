CREATE TABLE IF NOT EXISTS media_storage_operation (
 operation_id uuid PRIMARY KEY, media_id bigint NOT NULL REFERENCES media(media_id), generation bigint NOT NULL,
 attempt_token uuid NOT NULL UNIQUE, operation_type varchar(6) NOT NULL, object_key varchar(512) NOT NULL,
 staging_token uuid UNIQUE, status varchar(32) NOT NULL, accounting_status varchar(7) NOT NULL DEFAULT 'PENDING',
 expected_size bigint, expected_sha256 varchar(64), content_type varchar(128), device_id bigint, inode bigint,
 mount_identity varchar(256), journal_generation bigint, journal_sequence bigint, receipt_sha256 varchar(64),
 created_at timestamp NOT NULL, updated_at timestamp NOT NULL, completed_at timestamp, accounting_applied_at timestamp,
 UNIQUE(media_id, generation)
);
ALTER TABLE media_storage_operation ADD COLUMN IF NOT EXISTS device_id bigint;
ALTER TABLE media_storage_operation ADD COLUMN IF NOT EXISTS inode bigint;
ALTER TABLE media_storage_operation ADD COLUMN IF NOT EXISTS mount_identity varchar(256);
ALTER TABLE media_storage_operation ADD COLUMN IF NOT EXISTS journal_generation bigint;
ALTER TABLE media_storage_operation ADD COLUMN IF NOT EXISTS journal_sequence bigint;
ALTER TABLE media_storage_operation ADD COLUMN IF NOT EXISTS receipt_sha256 varchar(64);
ALTER TABLE media_storage_operation ALTER COLUMN accounting_status SET DEFAULT 'PENDING';
CREATE TABLE IF NOT EXISTS media_quota_account (
 account_id varchar(64) PRIMARY KEY, max_bytes bigint NOT NULL, published_bytes bigint NOT NULL,
 reserved_bytes bigint NOT NULL, updated_at timestamp NOT NULL
);
CREATE TABLE IF NOT EXISTS media_quota_reservation (
 operation_id uuid PRIMARY KEY REFERENCES media_storage_operation(operation_id),
 account_id varchar(64) NOT NULL REFERENCES media_quota_account(account_id),
 spool_bytes bigint NOT NULL, staging_bytes bigint NOT NULL, status varchar(8) NOT NULL,
 created_at timestamp NOT NULL, updated_at timestamp NOT NULL
);
CREATE TABLE IF NOT EXISTS media_upload_intent (
 media_id bigint PRIMARY KEY REFERENCES media(media_id), object_key varchar(512) NOT NULL,
 staging_token varchar(36) NOT NULL, content_type varchar(128), size_bytes bigint, sha256 varchar(64),
 status varchar(16) NOT NULL, created_at timestamp NOT NULL, updated_at timestamp NOT NULL
);

CREATE TABLE IF NOT EXISTS fire_media_upload_queue (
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
CREATE INDEX IF NOT EXISTS idx_fire_media_upload_due ON fire_media_upload_queue (available_at, lease_until);
