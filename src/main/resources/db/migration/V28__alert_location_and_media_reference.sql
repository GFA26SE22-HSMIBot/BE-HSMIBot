-- Phase 8: explicitly link alerts to a map zone and allow media to reference an alert.
-- The zone link is nullable for legacy alerts; API responses fall back to
-- mission_event.detected_zone_id when that legacy relationship is available.
ALTER TABLE alert ADD COLUMN IF NOT EXISTS zone_id bigint;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_alert_zone' AND conrelid = 'alert'::regclass) THEN
        ALTER TABLE alert ADD CONSTRAINT fk_alert_zone FOREIGN KEY (zone_id) REFERENCES zone(zone_id);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_alert_location_reference' AND conrelid = 'alert'::regclass) THEN
        ALTER TABLE alert ADD CONSTRAINT ck_alert_location_reference
            CHECK (zone_id IS NOT NULL OR mission_event_id IS NOT NULL);
    END IF;
END $$;

ALTER TABLE media ADD COLUMN IF NOT EXISTS alert_id bigint;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_media_alert' AND conrelid = 'media'::regclass) THEN
        ALTER TABLE media ADD CONSTRAINT fk_media_alert FOREIGN KEY (alert_id) REFERENCES alert(alert_id);
    END IF;
END $$;

ALTER TABLE alert_recipient ADD COLUMN IF NOT EXISTS snapshot_house_id bigint;
ALTER TABLE alert_recipient ADD COLUMN IF NOT EXISTS snapshot_house_name varchar(255);
ALTER TABLE alert_recipient ADD COLUMN IF NOT EXISTS snapshot_map_id bigint;
ALTER TABLE alert_recipient ADD COLUMN IF NOT EXISTS snapshot_map_name varchar(255);
ALTER TABLE alert_recipient ADD COLUMN IF NOT EXISTS snapshot_map_version varchar(255);
ALTER TABLE alert_recipient ADD COLUMN IF NOT EXISTS snapshot_map_resolution numeric(38,18);
ALTER TABLE alert_recipient ADD COLUMN IF NOT EXISTS snapshot_map_origin_x numeric(38,18);
ALTER TABLE alert_recipient ADD COLUMN IF NOT EXISTS snapshot_map_origin_y numeric(38,18);
ALTER TABLE alert_recipient ADD COLUMN IF NOT EXISTS snapshot_map_origin_yaw numeric(38,18);
ALTER TABLE alert_recipient ADD COLUMN IF NOT EXISTS snapshot_frame_id varchar(255);
ALTER TABLE alert_recipient ADD COLUMN IF NOT EXISTS snapshot_zone_id bigint;
ALTER TABLE alert_recipient ADD COLUMN IF NOT EXISTS snapshot_zone_key varchar(255);
ALTER TABLE alert_recipient ADD COLUMN IF NOT EXISTS snapshot_zone_name varchar(255);
ALTER TABLE alert_recipient ADD COLUMN IF NOT EXISTS snapshot_zone_boundary text;
