-- An endpoint belongs to at most one zone, and that zone must be on the same map.
-- zone_id stays nullable: a charger or park point may sit outside every zone.
ALTER TABLE zone
    ADD CONSTRAINT uq_zone_scope UNIQUE (map_id, zone_id);

ALTER TABLE endpoint
    ADD COLUMN zone_id bigint;

ALTER TABLE endpoint
    ADD CONSTRAINT fk_endpoint_zone
    FOREIGN KEY (map_id, zone_id) REFERENCES zone (map_id, zone_id);

CREATE INDEX ix_endpoint_zone ON endpoint (zone_id);
