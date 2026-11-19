-- Robot-originated system alerts (unknown person from the live camera, environment
-- anomalies, sensor offline) are House-scoped and carry neither a Zone nor a Mission
-- Event. Every other source keeps requiring a location reference.
ALTER TABLE alert DROP CONSTRAINT IF EXISTS ck_alert_location_reference;
ALTER TABLE alert ADD CONSTRAINT ck_alert_location_reference
    CHECK (zone_id IS NOT NULL OR mission_event_id IS NOT NULL OR source = 'ROBOT');
