-- Preserve V56 checksums and existing intent/Media rows.
ALTER TABLE media_upload_intent
    ALTER COLUMN content_type DROP NOT NULL,
    ALTER COLUMN size_bytes DROP NOT NULL,
    ALTER COLUMN sha256 DROP NOT NULL;

ALTER TABLE media_upload_intent DROP CONSTRAINT media_upload_intent_status_check;
ALTER TABLE media_upload_intent ADD CONSTRAINT ck_media_upload_intent_status_v57
    CHECK (status IN ('RECEIVING', 'PREPARED', 'FINALIZED', 'CONFLICT'));
ALTER TABLE media_upload_intent ADD CONSTRAINT ck_media_upload_intent_evidence_v57
    CHECK (
        (status = 'RECEIVING' AND content_type IS NULL AND size_bytes IS NULL AND sha256 IS NULL)
        OR (status IN ('PREPARED', 'FINALIZED') AND content_type IS NOT NULL AND size_bytes IS NOT NULL AND sha256 IS NOT NULL)
        OR status = 'CONFLICT'
    );

CREATE INDEX ix_media_upload_intent_receiving ON media_upload_intent (updated_at, media_id)
    WHERE status = 'RECEIVING';
