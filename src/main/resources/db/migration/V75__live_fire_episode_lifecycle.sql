-- Live fire episode lifecycle + evidence sync metadata (native pipeline).
ALTER TABLE live_fire_event
  ADD COLUMN IF NOT EXISTS episode_id varchar(64),
  ADD COLUMN IF NOT EXISTS lifecycle varchar(16),
  ADD COLUMN IF NOT EXISTS frame_id varchar(64),
  ADD COLUMN IF NOT EXISTS detected_at timestamptz,
  ADD COLUMN IF NOT EXISTS src_width integer,
  ADD COLUMN IF NOT EXISTS src_height integer,
  ADD COLUMN IF NOT EXISTS tensor_width integer,
  ADD COLUMN IF NOT EXISTS tensor_height integer,
  ADD COLUMN IF NOT EXISTS input_mode varchar(16),
  ADD COLUMN IF NOT EXISTS thumbnail_media_id bigint REFERENCES media(media_id);

CREATE INDEX IF NOT EXISTS ix_live_fire_episode ON live_fire_event(robot_id, episode_id, created_at DESC);
