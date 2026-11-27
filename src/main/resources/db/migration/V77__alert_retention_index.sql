-- Retention cleanup ranks alerts per house by newest first (created_at, alert_id).
-- Supports SELECT of excess rows without loading full Alert entities.
CREATE INDEX IF NOT EXISTS ix_alert_house_created_id
    ON alert (house_id, created_at DESC, alert_id DESC)
    WHERE house_id IS NOT NULL;
