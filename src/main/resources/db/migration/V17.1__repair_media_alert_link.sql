-- V18 creates an index using media.alert_id, but older clean baselines did
-- not create this nullable link in V1. Add it before V18 runs.
ALTER TABLE media
    ADD COLUMN IF NOT EXISTS alert_id bigint REFERENCES alert(alert_id);
