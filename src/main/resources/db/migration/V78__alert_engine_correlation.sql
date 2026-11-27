-- Alert Engine: multi-source fire correlation, location snapshot on alert, severity history.
-- Reuses existing alert / zone tables. No NAMED_AREA and no new zone table.

ALTER TABLE alert ADD COLUMN IF NOT EXISTS category varchar(32);
ALTER TABLE alert ADD COLUMN IF NOT EXISTS robot_id bigint;
ALTER TABLE alert ADD COLUMN IF NOT EXISTS correlation_key varchar(255);
ALTER TABLE alert ADD COLUMN IF NOT EXISTS map_id bigint;
ALTER TABLE alert ADD COLUMN IF NOT EXISTS map_version varchar(255);
ALTER TABLE alert ADD COLUMN IF NOT EXISTS zone_name_snapshot varchar(255);
ALTER TABLE alert ADD COLUMN IF NOT EXISTS position_x numeric(38, 18);
ALTER TABLE alert ADD COLUMN IF NOT EXISTS position_y numeric(38, 18);
ALTER TABLE alert ADD COLUMN IF NOT EXISTS robot_yaw numeric(38, 18);
ALTER TABLE alert ADD COLUMN IF NOT EXISTS pose_timestamp timestamptz;
ALTER TABLE alert ADD COLUMN IF NOT EXISTS observation_timestamp timestamptz;
ALTER TABLE alert ADD COLUMN IF NOT EXISTS location_status varchar(32);
ALTER TABLE alert ADD COLUMN IF NOT EXISTS location_source varchar(32);
ALTER TABLE alert ADD COLUMN IF NOT EXISTS first_detected_at timestamptz;
ALTER TABLE alert ADD COLUMN IF NOT EXISTS last_detected_at timestamptz;
ALTER TABLE alert ADD COLUMN IF NOT EXISTS has_ai_fire boolean NOT NULL DEFAULT false;
ALTER TABLE alert ADD COLUMN IF NOT EXISTS has_smoke boolean NOT NULL DEFAULT false;
ALTER TABLE alert ADD COLUMN IF NOT EXISTS has_temperature boolean NOT NULL DEFAULT false;

CREATE INDEX IF NOT EXISTS idx_alert_engine_open_correlation
    ON alert (house_id, category, correlation_key, status)
    WHERE status = 'OPEN' AND category IS NOT NULL;

CREATE TABLE IF NOT EXISTS alert_severity_history (
    history_id           bigserial PRIMARY KEY,
    alert_id             bigint       NOT NULL REFERENCES alert (alert_id) ON DELETE CASCADE,
    previous_severity     varchar(32),
    new_severity          varchar(32)  NOT NULL,
    reason               text         NOT NULL,
    source_type          varchar(64),
    observation_key      varchar(255),
    changed_at           timestamptz  NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_alert_severity_history_alert
    ON alert_severity_history (alert_id, changed_at);

CREATE TABLE IF NOT EXISTS alert_observation (
    observation_id       bigserial PRIMARY KEY,
    alert_id             bigint       NOT NULL REFERENCES alert (alert_id) ON DELETE CASCADE,
    observation_key      varchar(255) NOT NULL,
    source_type          varchar(64)  NOT NULL,
    observed_value       numeric(38, 18),
    unit                 varchar(32),
    threshold_value      numeric(38, 18),
    confidence           double precision,
    observed_at          timestamptz  NOT NULL,
    zone_id              bigint,
    zone_name_snapshot   varchar(255),
    position_x           numeric(38, 18),
    position_y           numeric(38, 18),
    location_status      varchar(32),
    media_id             bigint,
    created_at           timestamptz  NOT NULL DEFAULT now(),
    CONSTRAINT uq_alert_observation_key UNIQUE (observation_key)
);

CREATE INDEX IF NOT EXISTS idx_alert_observation_alert
    ON alert_observation (alert_id, observed_at);
