ALTER TABLE media ADD COLUMN IF NOT EXISTS object_key varchar(512);
ALTER TABLE media ADD COLUMN IF NOT EXISTS storage_url text;
ALTER TABLE media ADD COLUMN IF NOT EXISTS upload_attempt integer NOT NULL DEFAULT 0;
ALTER TABLE media ADD COLUMN IF NOT EXISTS last_upload_attempt_at timestamp(6) without time zone;
CREATE UNIQUE INDEX IF NOT EXISTS ux_media_object_key ON media(object_key) WHERE object_key IS NOT NULL;
