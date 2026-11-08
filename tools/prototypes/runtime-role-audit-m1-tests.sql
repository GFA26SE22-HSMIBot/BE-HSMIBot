\set ON_ERROR_STOP on

-- PostgreSQL 17 disposable clone only. Run after runtime-role-audit-m1-profile.sql.
\if :{?confirm_m1_clone}
\else
\echo Refusing to test roles without -v confirm_m1_clone=1
\quit 3
\endif

SELECT current_database() = 'runtime_acl_m1_candidate' AS confirmed_m1_database
\gset
\if :confirmed_m1_database
\else
\echo Refusing to test roles outside runtime_acl_m1_candidate
\quit 3
\endif

SELECT
    (SELECT NOT rolcanlogin AND NOT rolsuper AND NOT rolcreatedb
            AND NOT rolcreaterole AND NOT rolbypassrls
     FROM pg_catalog.pg_roles WHERE rolname = 'hsmibot_owner')
    AND (SELECT rolcanlogin AND NOT rolinherit
         FROM pg_catalog.pg_roles WHERE rolname = 'hsmibot_migrator_login')
    AND (SELECT rolcanlogin AND NOT rolsuper AND NOT rolcreatedb
                AND NOT rolcreaterole AND NOT rolbypassrls
         FROM pg_catalog.pg_roles WHERE rolname = 'hsmibot_runtime_login')
    AND pg_catalog.pg_has_role(
        'hsmibot_migrator_login', 'hsmibot_owner', 'SET'
    )
    AND NOT pg_catalog.pg_has_role(
        'hsmibot_runtime_login', 'hsmibot_owner', 'SET'
    )
    AND pg_catalog.pg_has_role(
        'hsmibot_runtime_login', 'hsmibot_runtime_guarded', 'USAGE'
    )
    AND NOT pg_catalog.has_schema_privilege(
        'hsmibot_runtime_login', 'public', 'CREATE'
    )
    AND NOT pg_catalog.has_sequence_privilege(
        'hsmibot_runtime_login', 'public.media_media_id_seq', 'USAGE'
    )
    AND NOT pg_catalog.has_sequence_privilege(
        'hsmibot_runtime_login', 'public.media_media_id_seq', 'UPDATE'
    )
    AND (
        SELECT count(*) = 5
        FROM pg_catalog.pg_class c
        JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'public'
          AND c.relname IN (
              'media',
              'media_storage_operation',
              'media_quota_reservation',
              'media_quota_account',
              'media_upload_intent'
          )
          AND c.relkind = 'r'
          AND c.relowner = 'hsmibot_owner'::regrole
    )
    AND pg_catalog.has_function_privilege(
        'hsmibot_runtime_login',
        'public.p03_guarded_finalize_upload(bigint,uuid,bigint,uuid)',
        'EXECUTE'
    )
    AND NOT EXISTS (
        SELECT 1
        FROM pg_catalog.pg_proc p
        JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
        WHERE n.nspname = 'public'
          AND p.oid <> 'public.p03_guarded_finalize_upload(bigint,uuid,bigint,uuid)'::regprocedure
          AND pg_catalog.has_function_privilege('hsmibot_runtime_login', p.oid, 'EXECUTE')
    ) AS passed
\gset role_profile_
\if :role_profile_passed
\echo role attributes, membership boundary, object ownership, and function allowlist passed
\else
\echo role profile or guarded-function allowlist assertion failed
\quit 1
\endif

SET ROLE hsmibot_runtime_login;

DO $test$
DECLARE
    v_table text;
    v_column text;
    v_command text;
BEGIN
    FOR v_table, v_column IN
        VALUES
            ('media', 'upload_status'),
            ('media_storage_operation', 'status'),
            ('media_quota_reservation', 'status'),
            ('media_quota_account', 'updated_at'),
            ('media_upload_intent', 'media_id')
    LOOP
        FOREACH v_command IN ARRAY ARRAY[
            format('INSERT INTO public.%I DEFAULT VALUES', v_table),
            format('UPDATE public.%I SET %I = %I WHERE false', v_table, v_column, v_column),
            format('DELETE FROM public.%I WHERE false', v_table),
            format('TRUNCATE TABLE public.%I', v_table)
        ]
        LOOP
            BEGIN
                EXECUTE v_command;
            EXCEPTION
                WHEN insufficient_privilege THEN
                    CONTINUE;
            END;
            RAISE EXCEPTION 'runtime unexpectedly executed protected DML: %', v_command;
        END LOOP;
    END LOOP;
END
$test$;

RESET ROLE;
\echo runtime direct-DML and TRUNCATE denials passed; pg_has_role confirmed owner SET is unavailable
