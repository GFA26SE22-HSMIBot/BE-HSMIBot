-- Multi-Map per House (docs/integration/multi-map-v1.md section 2). A House owns N Maps and one Active Map;
-- a Robot belongs to the House only. Additive and data-preserving: no row is deleted. The Active Map is set
-- only when it is verifiable from existing data; everything ambiguous stays null for the owner to activate.
DO $$
DECLARE n bigint;
BEGIN
    SELECT count(*) INTO n FROM map WHERE house_id IS NULL;
    IF n > 0 THEN
        RAISE EXCEPTION 'V63 stopped: % map row(s) have no house_id; review before multi-map', n;
    END IF;
    SELECT count(*) INTO n FROM (SELECT 1 FROM map GROUP BY house_id, robot_map_key HAVING count(*) > 1) d;
    IF n > 0 THEN
        RAISE EXCEPTION 'V63 stopped: % House(s) hold a duplicate robot_map_key; review before multi-map', n;
    END IF;
    SELECT count(*) INTO n FROM workflow WHERE house_id IS NULL;
    IF n > 0 THEN
        RAISE EXCEPTION 'V63 stopped: % workflow row(s) have no house_id; review before binding workflows to a Map', n;
    END IF;
END $$;

ALTER TABLE map DROP CONSTRAINT IF EXISTS uq_map_house;
ALTER TABLE map ADD CONSTRAINT uq_map_house_key UNIQUE (house_id, robot_map_key);
ALTER TABLE map ADD CONSTRAINT uq_map_house_scope UNIQUE (house_id, map_id);

-- SHA-256 of the stored PGM; the application fills legacy rows from storage on first read, never SQL.
ALTER TABLE map ADD COLUMN image_sha256 varchar(64);
ALTER TABLE map ADD CONSTRAINT ck_map_image_sha256 CHECK (image_sha256 IS NULL OR image_sha256 ~ '^[0-9a-f]{64}$');

ALTER TABLE house ADD COLUMN active_map_id bigint;
ALTER TABLE house ADD COLUMN previous_active_map_id bigint;
ALTER TABLE house ADD CONSTRAINT fk_house_active_map FOREIGN KEY (house_id, active_map_id) REFERENCES map (house_id, map_id);
ALTER TABLE house ADD CONSTRAINT fk_house_previous_active_map FOREIGN KEY (house_id, previous_active_map_id) REFERENCES map (house_id, map_id);
ALTER TABLE house ADD CONSTRAINT ck_house_previous_active_map CHECK (previous_active_map_id IS NULL OR previous_active_map_id <> active_map_id);

-- Initial Active Map only when verified: exactly one Map, READY, and no Robot of the House on another Map.
UPDATE house h SET active_map_id = m.map_id
  FROM map m
 WHERE m.house_id = h.house_id
   AND m.status = 'READY'
   AND (SELECT count(*) FROM map x WHERE x.house_id = h.house_id) = 1
   AND NOT EXISTS (SELECT 1 FROM robot r
                    WHERE r.house_id = h.house_id AND r.current_map_id IS NOT NULL AND r.current_map_id <> m.map_id);

-- Legacy pointer moved into the House: cleared only where it equals that House's new Active Map.
-- current_zone_id stays untouched (legacy, unmapped).
UPDATE robot r SET current_map_id = NULL
  FROM house h
 WHERE h.house_id = r.house_id
   AND h.active_map_id IS NOT NULL
   AND r.current_map_id = h.active_map_id;

ALTER TABLE workflow ADD COLUMN map_id bigint;
ALTER TABLE workflow ADD CONSTRAINT fk_workflow_map FOREIGN KEY (house_id, map_id) REFERENCES map (house_id, map_id);
CREATE INDEX ix_workflow_map ON workflow (map_id);

-- A House with exactly one Map: its workflows use that Map. The hidden Direct Goal workflow carries its
-- map in each goal, so it stays unbound.
UPDATE workflow w SET map_id = m.map_id
  FROM map m
 WHERE m.house_id = w.house_id
   AND (SELECT count(*) FROM map x WHERE x.house_id = w.house_id) = 1
   AND w.workflow_type IS DISTINCT FROM 'SYSTEM_DIRECT_GOAL';
