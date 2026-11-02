-- Additive: the patrol order of an Endpoint inside its Zone (V52). PATROL_ZONE drives first -> last, then back to the first.
-- The order is set together with zone_id; an Endpoint outside every Zone has neither.
ALTER TABLE endpoint ADD COLUMN zone_sequence_no integer;

ALTER TABLE endpoint ADD CONSTRAINT ck_endpoint_zone_sequence
    CHECK ((zone_id IS NULL AND zone_sequence_no IS NULL)
        OR (zone_id IS NOT NULL AND zone_sequence_no IS NOT NULL AND zone_sequence_no >= 1)); -- IS NOT NULL: NULL >= 1 would pass a CHECK

ALTER TABLE endpoint ADD CONSTRAINT uq_endpoint_zone_sequence UNIQUE (zone_id, zone_sequence_no);
