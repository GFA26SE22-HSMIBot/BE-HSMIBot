-- Async fire evidence MP4 association (JPEG remains media_id).
ALTER TABLE live_fire_event
  ADD COLUMN IF NOT EXISTS video_media_id bigint REFERENCES media(media_id);

CREATE INDEX IF NOT EXISTS ix_live_fire_video_media ON live_fire_event(video_media_id);
