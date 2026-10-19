ALTER TABLE gateway_message ADD COLUMN IF NOT EXISTS created_at timestamp(6) without time zone;
ALTER TABLE gateway_message ADD COLUMN IF NOT EXISTS updated_at timestamp(6) without time zone;
UPDATE gateway_message
SET created_at = COALESCE(created_at, received_at, current_timestamp),
    updated_at = COALESCE(updated_at, received_at, created_at, current_timestamp)
WHERE created_at IS NULL OR updated_at IS NULL;
ALTER TABLE gateway_message ALTER COLUMN created_at SET DEFAULT current_timestamp;
ALTER TABLE gateway_message ALTER COLUMN updated_at SET DEFAULT current_timestamp;
