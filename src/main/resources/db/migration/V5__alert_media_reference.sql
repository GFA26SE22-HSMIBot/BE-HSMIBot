-- Phase 8: media metadata may reference an alert in addition to a mission event.
-- Apply this migration before running with Hibernate ddl-auto=validate.
ALTER TABLE media ADD COLUMN alert_id bigint;
ALTER TABLE media ADD CONSTRAINT fk_media_alert FOREIGN KEY (alert_id) REFERENCES alert(alert_id);
