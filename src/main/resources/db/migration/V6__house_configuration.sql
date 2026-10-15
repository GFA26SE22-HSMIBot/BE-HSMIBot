DO $$ BEGIN
 IF EXISTS (SELECT house_id FROM away_mode GROUP BY house_id HAVING count(*)>1)
   OR EXISTS (SELECT 1 FROM away_mode WHERE house_id IS NULL OR
    (start_time IS NULL) <> (end_time IS NULL) OR start_time=end_time) THEN
   RAISE EXCEPTION 'Configuration migration requires review: invalid/duplicate AwayMode';
 END IF;
 IF EXISTS (SELECT house_id,metric FROM sensor_threshold GROUP BY house_id,metric HAVING count(*)>1)
   OR EXISTS (SELECT 1 FROM sensor_threshold WHERE house_id IS NULL OR metric IS NULL OR unit IS NULL
     OR warning_value IS NULL OR critical_value IS NULL OR warning_value>=critical_value) THEN
   RAISE EXCEPTION 'Configuration migration requires review: invalid/duplicate threshold';
 END IF;
END $$;
ALTER TABLE away_mode ADD COLUMN timezone varchar(255) NOT NULL DEFAULT 'Asia/Ho_Chi_Minh';
ALTER TABLE away_mode ALTER COLUMN house_id SET NOT NULL;
ALTER TABLE away_mode ADD CONSTRAINT uq_away_house UNIQUE(house_id);
ALTER TABLE away_mode ADD CONSTRAINT ck_away_times CHECK(
 (start_time IS NULL AND end_time IS NULL) OR (start_time IS NOT NULL AND end_time IS NOT NULL AND start_time<>end_time));
UPDATE away_mode SET enabled=COALESCE(enabled,false),
 movement_detection_enabled=COALESCE(movement_detection_enabled,false),
 intrusion_detection_enabled=COALESCE(intrusion_detection_enabled,false),
 fire_detection_enabled=COALESCE(fire_detection_enabled,false),
 notification_enabled=COALESCE(notification_enabled,false);
INSERT INTO away_mode(house_id,timezone,enabled,movement_detection_enabled,
 intrusion_detection_enabled,fire_detection_enabled,notification_enabled,created_at,updated_at)
 SELECT h.house_id,'Asia/Ho_Chi_Minh',false,false,false,false,false,
 (now() AT TIME ZONE 'UTC'),(now() AT TIME ZONE 'UTC') FROM house h
 WHERE NOT EXISTS(SELECT 1 FROM away_mode a WHERE a.house_id=h.house_id);
ALTER TABLE sensor_threshold ALTER COLUMN house_id SET NOT NULL;
ALTER TABLE sensor_threshold ALTER COLUMN metric SET NOT NULL;
ALTER TABLE sensor_threshold ALTER COLUMN unit SET NOT NULL;
ALTER TABLE sensor_threshold ALTER COLUMN warning_value SET NOT NULL;
ALTER TABLE sensor_threshold ALTER COLUMN critical_value SET NOT NULL;
ALTER TABLE sensor_threshold ADD CONSTRAINT uq_threshold_metric UNIQUE(house_id,metric);
ALTER TABLE sensor_threshold ADD CONSTRAINT ck_threshold_order CHECK(warning_value<critical_value);
