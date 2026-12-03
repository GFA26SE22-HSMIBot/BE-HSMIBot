-- Rename Zone NO_STOP -> FREE_SPEED (no speed limit; no stop-dwell enforcement).
-- Allow EndpointType.EXIT for emergency-exit markers (mapping/workflow filtering only in this phase).

ALTER TABLE zone DROP CONSTRAINT IF EXISTS ck_zone_type_v32;
ALTER TABLE zone DROP CONSTRAINT IF EXISTS ck_zone_type_v81;

UPDATE zone SET zone_type = 'FREE_SPEED' WHERE zone_type = 'NO_STOP';

ALTER TABLE zone
    ADD CONSTRAINT ck_zone_type_v82
    CHECK (zone_type IN ('KEEP_OUT', 'SPEED', 'FREE_SPEED'));

ALTER TABLE endpoint DROP CONSTRAINT IF EXISTS ck_endpoint_type_v79;
ALTER TABLE endpoint DROP CONSTRAINT IF EXISTS ck_endpoint_type_v32;
ALTER TABLE endpoint DROP CONSTRAINT IF EXISTS ck_endpoint_type_v81;
ALTER TABLE endpoint
    ADD CONSTRAINT ck_endpoint_type_v82
    CHECK (endpoint_type IN ('WAYPOINT', 'CHARGER', 'PARK', 'SAFE', 'EXIT'));
