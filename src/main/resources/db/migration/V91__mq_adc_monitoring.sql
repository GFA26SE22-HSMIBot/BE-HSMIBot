CREATE TABLE mq_adc_policy (
    house_id BIGINT NOT NULL REFERENCES house(house_id) ON DELETE CASCADE,
    sensor_type VARCHAR(8) NOT NULL CHECK (sensor_type IN ('MQ2', 'MQ135')),
    enabled BOOLEAN NOT NULL,
    direction VARCHAR(4) NOT NULL CHECK (direction IN ('RISE', 'FALL')),
    warning INTEGER NOT NULL CHECK (warning BETWEEN 0 AND 1023),
    critical INTEGER NOT NULL CHECK (critical BETWEEN 0 AND 1023),
    warning_clear INTEGER NOT NULL CHECK (warning_clear BETWEEN 0 AND 1023),
    critical_clear INTEGER NOT NULL CHECK (critical_clear BETWEEN 0 AND 1023),
    PRIMARY KEY (house_id, sensor_type),
    CHECK ((direction = 'RISE' AND warning_clear < warning AND warning <= critical_clear AND critical_clear < critical)
        OR (direction = 'FALL' AND warning_clear > warning AND warning >= critical_clear AND critical_clear > critical))
);

CREATE TABLE mq_adc_state (
    house_id BIGINT NOT NULL REFERENCES house(house_id) ON DELETE CASCADE,
    robot_id BIGINT NOT NULL REFERENCES robot(robot_id) ON DELETE CASCADE,
    sensor_type VARCHAR(8) NOT NULL CHECK (sensor_type IN ('MQ2', 'MQ135')),
    adc INTEGER CHECK (adc BETWEEN 0 AND 1023),
    level VARCHAR(12) NOT NULL CHECK (level IN ('NORMAL', 'WARNING', 'CRITICAL')),
    observed_at TIMESTAMP WITH TIME ZONE NOT NULL,
    archived_at TIMESTAMP WITH TIME ZONE,
    alert_id BIGINT REFERENCES alert(alert_id) ON DELETE SET NULL,
    PRIMARY KEY (house_id, robot_id, sensor_type)
);

CREATE TABLE mq_adc_history (
    house_id BIGINT NOT NULL REFERENCES house(house_id) ON DELETE CASCADE,
    robot_id BIGINT NOT NULL REFERENCES robot(robot_id) ON DELETE CASCADE,
    sensor_type VARCHAR(8) NOT NULL CHECK (sensor_type IN ('MQ2', 'MQ135')),
    adc INTEGER NOT NULL CHECK (adc BETWEEN 0 AND 1023),
    level VARCHAR(12) NOT NULL CHECK (level IN ('NORMAL', 'WARNING', 'CRITICAL', 'DISABLED')),
    observed_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (house_id, robot_id, sensor_type, observed_at)
);

CREATE INDEX ix_mq_adc_history_observed_at ON mq_adc_history (observed_at);
