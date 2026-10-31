-- Additive: record who caused each media and when automatic retention may remove it.
-- Existing rows keep media_source NULL (unknown origin) and are never deleted automatically.
ALTER TABLE media ADD COLUMN media_source varchar(32);
ALTER TABLE media ADD COLUMN retention_class varchar(32);
ALTER TABLE media ADD COLUMN pinned boolean NOT NULL DEFAULT false;
ALTER TABLE media ADD COLUMN expires_at timestamp(6);
ALTER TABLE media ADD COLUMN deleted_at timestamp(6);
ALTER TABLE media ADD COLUMN cleanup_attempted_at timestamp(6);
ALTER TABLE media ADD CONSTRAINT ck_media_source CHECK(media_source IS NULL OR media_source IN ('ROBOT_EVENT','USER_REQUEST','FACE_REGISTRATION'));
ALTER TABLE media ADD CONSTRAINT ck_media_retention_class CHECK(retention_class IS NULL OR retention_class IN ('KNOWN','UNKNOWN','UNVERIFIED','FIRE','MOTION'));
-- Only automatically created Robot evidence can ever carry an expiry.
ALTER TABLE media ADD CONSTRAINT ck_media_expiry_robot_event CHECK(expires_at IS NULL OR media_source='ROBOT_EVENT');
CREATE INDEX ix_media_retention_due ON media(expires_at) WHERE media_source='ROBOT_EVENT' AND pinned=false AND upload_status='AVAILABLE';
