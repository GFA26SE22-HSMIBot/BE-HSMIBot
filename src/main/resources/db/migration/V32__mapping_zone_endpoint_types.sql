UPDATE zone SET zone_type = upper(zone_type) WHERE zone_type IS NOT NULL;
UPDATE endpoint SET endpoint_type = upper(endpoint_type) WHERE endpoint_type IS NOT NULL;

DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM zone
        WHERE zone_type IS NULL
           OR upper(zone_type) NOT IN ('KEEP_OUT', 'SPEED', 'NO_STOP')
    ) THEN
        RAISE EXCEPTION 'zone_type contains NULL or unsupported values; review mapping data before V32';
    END IF;

    IF EXISTS (
        SELECT 1 FROM endpoint
        WHERE endpoint_type IS NULL
           OR upper(endpoint_type) NOT IN ('WAYPOINT', 'CHARGER', 'PARK')
    ) THEN
        RAISE EXCEPTION 'endpoint_type contains NULL or unsupported values; review mapping data before V32';
    END IF;
END $$;

ALTER TABLE zone
    ADD CONSTRAINT ck_zone_type_v32
    CHECK (zone_type IN ('KEEP_OUT', 'SPEED', 'NO_STOP'));

ALTER TABLE endpoint
    ADD CONSTRAINT ck_endpoint_type_v32
    CHECK (endpoint_type IN ('WAYPOINT', 'CHARGER', 'PARK'));
