-- Intent describes a fully written, fsynced staging file before publication.
-- This migration does not alter or classify historical media rows.
CREATE TABLE media_upload_intent (
    media_id bigint PRIMARY KEY REFERENCES media(media_id),
    object_key varchar(512) NOT NULL,
    staging_token varchar(36) NOT NULL,
    content_type varchar(128) NOT NULL,
    size_bytes bigint NOT NULL CHECK (size_bytes >= 0),
    sha256 varchar(64) NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    status varchar(16) NOT NULL CHECK (status IN ('PREPARED', 'FINALIZED', 'CONFLICT')),
    created_at timestamp(6) NOT NULL,
    updated_at timestamp(6) NOT NULL,
    CONSTRAINT uq_media_upload_intent_staging UNIQUE (staging_token),
    CONSTRAINT ck_media_upload_intent_token CHECK (staging_token ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$')
);
CREATE INDEX ix_media_upload_intent_pending ON media_upload_intent (updated_at, media_id) WHERE status = 'PREPARED';
