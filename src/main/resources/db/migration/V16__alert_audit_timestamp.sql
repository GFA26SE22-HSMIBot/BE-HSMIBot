-- Alert inherits both audit timestamps. V1 included only created_at.
-- Keep existing alert data and leave historical update times unknown.
ALTER TABLE alert ADD COLUMN IF NOT EXISTS updated_at timestamp(6) without time zone;
