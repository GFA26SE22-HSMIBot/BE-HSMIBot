-- Additive foundation only: does not alter or classify existing Media or V56/V57 intent rows.
CREATE TABLE media_storage_operation (
    operation_id uuid PRIMARY KEY,
    media_id bigint NOT NULL REFERENCES media(media_id),
    generation bigint NOT NULL CHECK (generation > 0),
    attempt_token uuid NOT NULL UNIQUE,
    operation_type varchar(6) NOT NULL CHECK (operation_type IN ('UPLOAD', 'DELETE')),
    object_key varchar(512) NOT NULL,
    staging_token uuid UNIQUE,
    status varchar(32) NOT NULL,
    accounting_status varchar(7) NOT NULL DEFAULT 'PENDING' CHECK (accounting_status IN ('PENDING', 'APPLIED')),
    expected_size bigint CHECK (expected_size >= 0),
    expected_sha256 varchar(64) CHECK (expected_sha256 ~ '^[0-9a-f]{64}$'),
    content_type varchar(128),
    device_id bigint CHECK (device_id >= 0),
    inode bigint CHECK (inode >= 0),
    mount_identity varchar(256),
    journal_generation bigint CHECK (journal_generation >= 0),
    journal_sequence bigint CHECK (journal_sequence >= 0),
    receipt_sha256 varchar(64) CHECK (receipt_sha256 ~ '^[0-9a-f]{64}$'),
    created_at timestamp(6) NOT NULL,
    updated_at timestamp(6) NOT NULL,
    completed_at timestamp(6),
    accounting_applied_at timestamp(6),
    CONSTRAINT uq_media_storage_operation_generation UNIQUE (media_id, generation),
    CONSTRAINT ck_media_storage_operation_key CHECK (object_key <> ''),
    CONSTRAINT ck_media_storage_operation_type_status CHECK (
        (operation_type = 'UPLOAD' AND staging_token IS NOT NULL AND status IN ('RECEIVING','PREPARED','FINALIZED','ABORTED','CONFLICT')) OR
        (operation_type = 'DELETE' AND staging_token IS NULL AND status IN ('DELETE_PREPARED','DELETE_EFFECT_CONFIRMED','FINALIZED','ABORTED','CONFLICT'))
    ),
    CONSTRAINT ck_media_storage_operation_upload_evidence CHECK (
        operation_type <> 'UPLOAD' OR status NOT IN ('PREPARED','FINALIZED') OR
        (expected_size IS NOT NULL AND expected_sha256 IS NOT NULL AND content_type IS NOT NULL AND content_type <> '')
    ),
    CONSTRAINT ck_media_storage_operation_receiving CHECK (
        status <> 'RECEIVING' OR (expected_size IS NULL AND expected_sha256 IS NULL AND content_type IS NULL)
    ),
    CONSTRAINT ck_media_storage_operation_delete_evidence CHECK (
        operation_type <> 'DELETE' OR status NOT IN ('DELETE_PREPARED','DELETE_EFFECT_CONFIRMED','FINALIZED') OR
        (expected_size IS NOT NULL AND expected_sha256 IS NOT NULL AND device_id IS NOT NULL AND inode IS NOT NULL AND mount_identity IS NOT NULL AND mount_identity <> '')
    ),
    CONSTRAINT ck_media_storage_operation_delete_receipt CHECK (
        operation_type <> 'DELETE' OR status NOT IN ('DELETE_EFFECT_CONFIRMED','FINALIZED') OR
        (journal_generation IS NOT NULL AND journal_sequence IS NOT NULL AND receipt_sha256 IS NOT NULL)
    ),
    CONSTRAINT ck_media_storage_operation_accounting CHECK (
        (status = 'FINALIZED' AND accounting_status = 'APPLIED' AND completed_at IS NOT NULL AND accounting_applied_at IS NOT NULL) OR
        (status = 'ABORTED' AND accounting_status = 'PENDING' AND completed_at IS NOT NULL AND accounting_applied_at IS NULL) OR
        (status NOT IN ('FINALIZED','ABORTED') AND accounting_status = 'PENDING' AND completed_at IS NULL AND accounting_applied_at IS NULL)
    )
);
CREATE UNIQUE INDEX ux_media_storage_operation_unresolved ON media_storage_operation (media_id)
    WHERE status IN ('RECEIVING','PREPARED','DELETE_PREPARED','DELETE_EFFECT_CONFIRMED','CONFLICT');
CREATE INDEX ix_media_storage_operation_recovery ON media_storage_operation (status, updated_at, operation_id);

-- Empty until explicitly provisioned/configured; no implicit quota value is inserted.
CREATE TABLE media_quota_account (
    account_id varchar(64) PRIMARY KEY,
    max_bytes bigint NOT NULL CHECK (max_bytes >= 0),
    published_bytes bigint NOT NULL CHECK (published_bytes >= 0),
    reserved_bytes bigint NOT NULL CHECK (reserved_bytes >= 0),
    updated_at timestamp(6) NOT NULL,
    CONSTRAINT ck_media_quota_account_limit CHECK (published_bytes <= max_bytes AND reserved_bytes <= max_bytes - published_bytes)
);
CREATE TABLE media_quota_reservation (
    operation_id uuid PRIMARY KEY REFERENCES media_storage_operation(operation_id),
    account_id varchar(64) NOT NULL REFERENCES media_quota_account(account_id),
    spool_bytes bigint NOT NULL CHECK (spool_bytes >= 0),
    staging_bytes bigint NOT NULL CHECK (staging_bytes >= 0),
    status varchar(8) NOT NULL CHECK (status IN ('HELD', 'RELEASED')),
    created_at timestamp(6) NOT NULL,
    updated_at timestamp(6) NOT NULL,
    CONSTRAINT ck_media_quota_reservation_released CHECK (status <> 'RELEASED' OR (spool_bytes = 0 AND staging_bytes = 0))
);
