ALTER TABLE alert ADD COLUMN IF NOT EXISTS house_id bigint REFERENCES house(house_id);
ALTER TABLE alert ADD COLUMN IF NOT EXISTS dedupe_key varchar(180);
ALTER TABLE alert ADD COLUMN IF NOT EXISTS cooldown_key varchar(255);
ALTER TABLE alert ADD COLUMN IF NOT EXISTS cooldown_until timestamp(6) without time zone;
UPDATE alert a SET house_id = r.house_id FROM mission_event e JOIN mission m ON m.mission_id=e.mission_id JOIN robot r ON r.robot_id=m.robot_id WHERE a.mission_event_id=e.mission_event_id AND a.house_id IS NULL;
CREATE UNIQUE INDEX IF NOT EXISTS ux_alert_dedupe_key ON alert(dedupe_key) WHERE dedupe_key IS NOT NULL;
CREATE INDEX IF NOT EXISTS ix_alert_cooldown ON alert(house_id, cooldown_key, created_at);

ALTER TABLE media ADD COLUMN IF NOT EXISTS upload_status varchar(32);
ALTER TABLE media ADD COLUMN IF NOT EXISTS upload_error text;
ALTER TABLE media ADD COLUMN IF NOT EXISTS uploaded_at timestamp(6) without time zone;
UPDATE media SET upload_status='PENDING' WHERE upload_status IS NULL;
CREATE UNIQUE INDEX IF NOT EXISTS ux_media_alert_file_path ON media(alert_id, file_path) WHERE alert_id IS NOT NULL AND file_path IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS ux_media_event_file_path ON media(mission_event_id, file_path) WHERE mission_event_id IS NOT NULL AND file_path IS NOT NULL;
