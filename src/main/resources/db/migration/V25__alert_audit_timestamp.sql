-- Alert extends AuditableEntity; older baseline schemas omitted updated_at.
-- Add the column without rewriting existing alert data so Hibernate validation
-- and future updates remain compatible with deployed databases.
ALTER TABLE alert ADD COLUMN IF NOT EXISTS updated_at timestamp(6) without time zone;
UPDATE alert SET updated_at = COALESCE(updated_at, created_at, current_timestamp)
WHERE updated_at IS NULL;
