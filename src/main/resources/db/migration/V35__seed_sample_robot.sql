-- Seed one clearly identifiable, non-production sample Robot.
-- The Robot belongs to the first ACTIVE House only when such a House exists.
-- No synthetic Account or House is created. Map/Zone references are populated
-- only from READY/ACTIVE resources belonging to that same House.
INSERT INTO robot(
    house_id,
    robot_name,
    serial_number,
    model,
    firmware_version,
    hardware_version,
    ip_address,
    mac_address,
    status,
    battery_level,
    battery_voltage,
    current_map_id,
    current_zone_id,
    last_position_x,
    last_position_y,
    last_orientation,
    last_seen_at,
    created_at,
    updated_at
)
SELECT
    h.house_id,
    'HSMIBot Sample Robot',
    'HSMI-SAMPLE-001',
    'HSMIBot-MK1',
    '1.0.0-sample',
    '1.0-sample',
    '192.0.2.10',
    '02:00:00:00:00:01',
    'OFFLINE',
    100.00,
    12.60,
    m.map_id,
    z.zone_id,
    0.00,
    0.00,
    0.00,
    NULL,
    CURRENT_TIMESTAMP,
    CURRENT_TIMESTAMP
FROM (
    SELECT house_id
    FROM house
    WHERE status = 'ACTIVE'
    ORDER BY house_id
    LIMIT 1
) h
LEFT JOIN LATERAL (
    SELECT map_id
    FROM map
    WHERE house_id = h.house_id AND status = 'READY'
    ORDER BY map_id
    LIMIT 1
) m ON TRUE
LEFT JOIN LATERAL (
    SELECT zone_id
    FROM zone
    WHERE map_id = m.map_id AND status = 'ACTIVE'
    ORDER BY zone_id
    LIMIT 1
) z ON TRUE
WHERE NOT EXISTS (
    SELECT 1 FROM robot WHERE serial_number = 'HSMI-SAMPLE-001'
);
