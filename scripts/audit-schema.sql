-- Read-only inventory. Run using psql -X -v ON_ERROR_STOP=1 -f scripts/audit-schema.sql.
-- Set search_path to the intended application schema before using this script.
BEGIN READ ONLY;
SET LOCAL statement_timeout = '15s';
SELECT current_schema() AS inspected_schema;
SELECT table_name FROM information_schema.tables
 WHERE table_schema=current_schema() AND table_name='flyway_schema_history';
-- Use a transaction-local setting to build an optional read-only history query.
SELECT format('SELECT version, description, script, checksum, success FROM %I.flyway_schema_history ORDER BY installed_rank', current_schema())
 WHERE to_regclass(format('%I.flyway_schema_history', current_schema())) IS NOT NULL
\gexec
SELECT table_name, column_name, data_type, udt_name, is_nullable,
       character_maximum_length, numeric_precision, numeric_scale
 FROM information_schema.columns
 WHERE table_schema=current_schema() ORDER BY table_name, ordinal_position;
SELECT conrelid::regclass AS table_name, conname, contype, pg_get_constraintdef(oid) AS definition
 FROM pg_constraint WHERE connamespace=current_schema()::regnamespace
 ORDER BY conrelid::regclass::text, conname;
SELECT tablename, indexname, indexdef FROM pg_indexes
 WHERE schemaname=current_schema() ORDER BY tablename,indexname;
COMMIT;
