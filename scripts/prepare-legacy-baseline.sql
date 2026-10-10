-- One-time preparation for the inspected public Hibernate schema.
-- Run with psql -v ON_ERROR_STOP=1 after backup and schema review.
-- Keeps the empty history table; never deletes business data or migration history.
BEGIN;
DO $$
DECLARE
    history_rows bigint;
    old_index record;
BEGIN
    IF to_regclass('public.account') IS NULL THEN
        RAISE EXCEPTION 'No legacy public.account table; use normal migrations for an empty database';
    END IF;
    IF to_regclass('public.flyway_schema_history') IS NOT NULL THEN
        EXECUTE 'LOCK TABLE public.flyway_schema_history IN ACCESS EXCLUSIVE MODE';
        EXECUTE 'SELECT count(*) FROM public.flyway_schema_history' INTO history_rows;
        IF history_rows <> 0 THEN
            RAISE EXCEPTION 'Flyway history is not empty; stop and inspect, do not re-baseline';
        END IF;
        IF to_regclass('public.flyway_schema_history_legacy_empty') IS NOT NULL THEN
            RAISE EXCEPTION 'Archived history already exists; stop and inspect';
        END IF;
        ALTER TABLE public.flyway_schema_history RENAME TO flyway_schema_history_legacy_empty;
        -- Table rename leaves index names unchanged; free names for the new history table.
        FOR old_index IN
            SELECT indexname FROM pg_indexes
            WHERE schemaname = 'public' AND tablename = 'flyway_schema_history_legacy_empty'
        LOOP
            EXECUTE format('ALTER INDEX public.%I RENAME TO %I',
                old_index.indexname, old_index.indexname || '_legacy_empty');
        END LOOP;
    END IF;
END $$;
COMMIT;
