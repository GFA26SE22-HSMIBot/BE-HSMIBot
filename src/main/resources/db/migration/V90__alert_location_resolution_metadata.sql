ALTER TABLE alert ADD COLUMN location_map_hash VARCHAR(64);
ALTER TABLE alert ADD COLUMN location_resolved_at TIMESTAMP WITH TIME ZONE;
