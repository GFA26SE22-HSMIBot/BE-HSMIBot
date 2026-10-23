-- Indexes supporting Map dependency checks and lifecycle transitions.
-- No data is deleted or rewritten.
CREATE INDEX IF NOT EXISTS ix_map_house_status ON map(house_id, status);
CREATE INDEX IF NOT EXISTS ix_zone_map_status ON zone(map_id, status);
CREATE INDEX IF NOT EXISTS ix_endpoint_map ON endpoint(map_id);
CREATE INDEX IF NOT EXISTS ix_endpoint_group_map ON endpoint_group(map_id);
CREATE INDEX IF NOT EXISTS ix_robot_current_map ON robot(current_map_id);
CREATE INDEX IF NOT EXISTS ix_mission_event_detected_zone ON mission_event(detected_zone_id);
