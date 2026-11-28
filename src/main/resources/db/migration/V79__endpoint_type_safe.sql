-- Phase 1 Emergency Response: allow EndpointType.SAFE for emergency retreat candidates.
-- No new tables or columns. SAFE endpoints stay on the existing endpoint table.
-- SAFE must not be used as PATROL_ZONE stops or MOVE_TO_POINT mission targets (enforced in application code).

ALTER TABLE endpoint DROP CONSTRAINT IF EXISTS ck_endpoint_type_v32;

ALTER TABLE endpoint
    ADD CONSTRAINT ck_endpoint_type_v79
    CHECK (endpoint_type IN ('WAYPOINT', 'CHARGER', 'PARK', 'SAFE'));
