-- Repair only the Map lifecycle constraint introduced by V36.
-- Existing invalid rows are reported and block the migration; no business data
-- is rewritten or deleted to make the constraint pass.
DO $$
DECLARE
    constraint_schema text;
    constraint_table text;
    constraint_count bigint;
    invalid_count bigint;
BEGIN
    IF to_regclass('map') IS NULL THEN
        RAISE EXCEPTION 'V46 requires table map to exist';
    END IF;

    SELECT count(*)
      INTO constraint_count
      FROM pg_constraint pc
      JOIN pg_class c ON c.oid = pc.conrelid
      JOIN pg_namespace n ON n.oid = c.relnamespace
     WHERE pc.conname = 'ck_map_metadata'
       AND n.nspname = current_schema();
    IF constraint_count > 1 THEN
        RAISE EXCEPTION 'V46 found % constraints named ck_map_metadata; review schema before continuing', constraint_count;
    END IF;

    SELECT n.nspname, c.relname
      INTO constraint_schema, constraint_table
      FROM pg_constraint pc
      JOIN pg_class c ON c.oid = pc.conrelid
      JOIN pg_namespace n ON n.oid = c.relnamespace
     WHERE pc.conname = 'ck_map_metadata'
       AND n.nspname = current_schema();

    IF constraint_table IS NOT NULL
       AND (constraint_schema <> current_schema() OR constraint_table <> 'map') THEN
        RAISE EXCEPTION 'V46 found ck_map_metadata on unexpected relation %.%', constraint_schema, constraint_table;
    END IF;

    SELECT count(*)
      INTO invalid_count
      FROM map
     WHERE status IS DISTINCT FROM 'READY'
       AND status IS DISTINCT FROM 'INACTIVE';
    IF invalid_count > 0 THEN
        RAISE EXCEPTION 'V46 stopped: % map row(s) have unsupported status; review data before changing ck_map_metadata', invalid_count;
    END IF;

    SELECT count(*)
      INTO invalid_count
      FROM map
     WHERE resolution IS NULL OR resolution <= 0
        OR width IS NULL OR width <= 0
        OR height IS NULL OR height <= 0
        OR width::numeric * height::numeric > 25000000;
    IF invalid_count > 0 THEN
        RAISE EXCEPTION 'V46 stopped: % map row(s) violate metadata dimensions; no data was changed', invalid_count;
    END IF;

    IF constraint_table IS NOT NULL THEN
        ALTER TABLE map DROP CONSTRAINT ck_map_metadata;
    END IF;

    ALTER TABLE map ADD CONSTRAINT ck_map_metadata
        CHECK (status IN ('READY','INACTIVE')
           AND resolution > 0
           AND width > 0
           AND height > 0
           AND width::numeric * height::numeric <= 25000000);
END $$;
