-- Forward-only cleanup after the observation-based release is healthy.
-- A final reconciliation includes events written by an old image during rollback.
INSERT INTO alert_observation (
    alert_id, observation_key, source_type, confidence, observed_at, media_id,
    robot_id, config_version, image_source, bbox_json, video_media_id, created_at
)
SELECT e.alert_id, 'person-event:' || e.robot_id || ':' || e.event_key,
       'PERSON_DETECTED', e.confidence, e.detected_at, e.image_media_id,
       e.robot_id, e.config_version, e.source, e.bbox_json, e.video_media_id, e.created_at
FROM person_detection_event e
WHERE NOT EXISTS (
    SELECT 1 FROM alert_observation o
    WHERE o.observation_key = 'person-event:' || e.robot_id || ':' || e.event_key
);

DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM person_detection_event e
        LEFT JOIN alert_observation o
          ON o.observation_key = 'person-event:' || e.robot_id || ':' || e.event_key
        WHERE o.observation_id IS NULL OR o.alert_id IS DISTINCT FROM e.alert_id
          OR o.media_id IS DISTINCT FROM e.image_media_id
          OR o.video_media_id IS DISTINCT FROM e.video_media_id
          OR o.robot_id IS DISTINCT FROM e.robot_id
          OR o.config_version IS DISTINCT FROM e.config_version
          OR o.image_source IS DISTINCT FROM e.source
          OR o.confidence IS DISTINCT FROM e.confidence
          OR o.bbox_json IS DISTINCT FROM e.bbox_json
          OR o.observed_at IS DISTINCT FROM e.detected_at
    ) THEN
        RAISE EXCEPTION 'Person event to alert_observation final reconciliation mismatch';
    END IF;
END $$;

DROP TABLE person_detection_event;
