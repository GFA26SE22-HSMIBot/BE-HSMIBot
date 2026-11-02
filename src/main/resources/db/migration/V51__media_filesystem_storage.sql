ALTER TABLE media
    ADD COLUMN storage_provider varchar(32),
    ADD COLUMN storage_sha256 varchar(64),
    ADD COLUMN storage_size_bytes bigint,
    ADD COLUMN storage_migrated_at timestamp(6);

ALTER TABLE media
    ADD CONSTRAINT ck_media_storage_provider CHECK (storage_provider IS NULL OR storage_provider = 'LOCAL_VPS'),
    ADD CONSTRAINT ck_media_storage_sha256 CHECK (storage_sha256 IS NULL OR storage_sha256 ~ '^[0-9a-f]{64}$'),
    ADD CONSTRAINT ck_media_storage_size CHECK (storage_size_bytes IS NULL OR storage_size_bytes >= 0);