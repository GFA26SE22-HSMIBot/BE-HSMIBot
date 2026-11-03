-- Monotonic per-map counters for server-issued ZONE_0001 / EP_0001 keys.
-- The value only increases, including across deletes, so a freed number is never issued again.
ALTER TABLE map ADD COLUMN next_zone_key_no bigint NOT NULL DEFAULT 1 CHECK (next_zone_key_no > 0);
ALTER TABLE map ADD COLUMN next_endpoint_key_no bigint NOT NULL DEFAULT 1 CHECK (next_endpoint_key_no > 0);

UPDATE map m
SET next_zone_key_no = GREATEST(m.next_zone_key_no, COALESCE((
    SELECT MAX(CAST(SUBSTRING(z.zone_key FROM 6) AS bigint)) + 1
    FROM zone z
    WHERE z.map_id = m.map_id AND z.zone_key ~ '^ZONE_[0-9]{1,9}$'
), 1));

UPDATE map m
SET next_endpoint_key_no = GREATEST(m.next_endpoint_key_no, COALESCE((
    SELECT MAX(CAST(SUBSTRING(e.endpoint_key FROM 4) AS bigint)) + 1
    FROM endpoint e
    WHERE e.map_id = m.map_id AND e.endpoint_key ~ '^EP_[0-9]{1,9}$'
), 1));
