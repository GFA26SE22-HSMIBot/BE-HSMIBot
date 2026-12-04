-- Move Person occurrences into the existing alert observation/evidence model.
-- Keep the V83 table temporarily so a failed rollout can still use the old image.
ALTER TABLE alert_observation ADD COLUMN robot_id bigint REFERENCES robot(robot_id);
ALTER TABLE alert_observation ADD COLUMN config_version bigint;
ALTER TABLE alert_observation ADD COLUMN image_source varchar(3);
ALTER TABLE alert_observation ADD COLUMN bbox_json varchar(128);
ALTER TABLE alert_observation ADD COLUMN video_media_id bigint REFERENCES media(media_id);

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
        RAISE EXCEPTION 'Person event to alert_observation backfill mismatch';
    END IF;
END $$;

ALTER TABLE alert_observation ADD CONSTRAINT ck_person_observation_fields CHECK (
    source_type <> 'PERSON_DETECTED' OR
    (robot_id IS NOT NULL AND config_version IS NOT NULL AND config_version >= 0
     AND image_source IN ('RGB', 'IR') AND bbox_json IS NOT NULL
     AND confidence BETWEEN 0 AND 1 AND media_id IS NOT NULL)
);

CREATE INDEX ix_person_observation_robot_key
    ON alert_observation(robot_id, observation_key)
    WHERE source_type = 'PERSON_DETECTED';
CREATE INDEX ix_person_observation_image
    ON alert_observation(media_id) WHERE source_type = 'PERSON_DETECTED';
CREATE INDEX ix_person_observation_video
    ON alert_observation(video_media_id) WHERE source_type = 'PERSON_DETECTED';
