\set ON_ERROR_STOP on
\if :{?runtime_role}
\else
\echo Set runtime_role to the authorized application login name with -v runtime_role=<name>.
\quit 3
\endif

-- Read-only catalog export for an authorized database. Never queries pg_authid,
-- role password fields, environment variables, or application data.
BEGIN READ ONLY;

SELECT current_setting('server_version') AS server_version,
       current_database() AS database_name,
       session_user AS exporter_session_user,
       current_user AS exporter_current_user,
       :'runtime_role'::regrole::text AS requested_runtime_role;

SELECT rolname, rolsuper, rolinherit, rolcreaterole, rolcreatedb,
       rolcanlogin, rolreplication, rolbypassrls
FROM pg_catalog.pg_roles
WHERE oid = :'runtime_role'::regrole;

WITH RECURSIVE role_edges(member, roleid, grantor, admin_option, inherit_option, set_option) AS (
    SELECT am.member, am.roleid, am.grantor, am.admin_option, am.inherit_option, am.set_option
    FROM pg_catalog.pg_auth_members am
    WHERE am.member = :'runtime_role'::regrole
    UNION
    SELECT am.member, am.roleid, am.grantor, am.admin_option, am.inherit_option, am.set_option
    FROM pg_catalog.pg_auth_members am
    JOIN role_edges parent_edge ON am.member = parent_edge.roleid
)
SELECT pg_catalog.pg_get_userbyid(member) AS member_role,
       pg_catalog.pg_get_userbyid(roleid) AS granted_role,
       pg_catalog.pg_get_userbyid(grantor) AS grantor_role,
       admin_option, inherit_option, set_option
FROM role_edges
ORDER BY member_role, granted_role;

SELECT d.datname, pg_catalog.pg_get_userbyid(d.datdba) AS owner,
       d.datacl::text AS acl,
       has_database_privilege(:'runtime_role', d.oid, 'CONNECT') AS effective_connect,
       has_database_privilege(:'runtime_role', d.oid, 'CREATE') AS effective_create,
       has_database_privilege(:'runtime_role', d.oid, 'TEMPORARY') AS effective_temporary
FROM pg_catalog.pg_database d
WHERE d.datname = current_database();

SELECT n.nspname AS schema_name, pg_catalog.pg_get_userbyid(n.nspowner) AS owner,
       n.nspacl::text AS acl,
       has_schema_privilege(:'runtime_role', n.oid, 'USAGE') AS effective_usage,
       has_schema_privilege(:'runtime_role', n.oid, 'CREATE') AS effective_create
FROM pg_catalog.pg_namespace n
WHERE n.nspname NOT IN ('information_schema')
  AND n.nspname NOT LIKE 'pg_%'
ORDER BY n.nspname;

SELECT n.nspname AS schema_name, c.relname AS object_name, c.relkind,
       pg_catalog.pg_get_userbyid(c.relowner) AS owner, c.relacl::text AS acl,
       c.relrowsecurity AS row_security_enabled,
       c.relforcerowsecurity AS row_security_forced,
       CASE WHEN c.relkind = 'S' THEN has_sequence_privilege(:'runtime_role', c.oid, 'USAGE')
            ELSE has_table_privilege(:'runtime_role', c.oid, 'SELECT') END AS effective_select_or_usage,
       CASE WHEN c.relkind = 'S' THEN has_sequence_privilege(:'runtime_role', c.oid, 'SELECT')
            ELSE has_table_privilege(:'runtime_role', c.oid, 'INSERT') END AS effective_select_or_insert,
       CASE WHEN c.relkind = 'S' THEN has_sequence_privilege(:'runtime_role', c.oid, 'UPDATE')
            ELSE has_table_privilege(:'runtime_role', c.oid, 'UPDATE') END AS effective_update,
       CASE WHEN c.relkind = 'S' THEN false
            ELSE has_table_privilege(:'runtime_role', c.oid, 'DELETE') END AS effective_delete,
       CASE WHEN c.relkind = 'S' THEN false
            ELSE has_table_privilege(:'runtime_role', c.oid, 'TRUNCATE') END AS effective_truncate,
       CASE WHEN c.relkind = 'S' THEN false
            ELSE has_table_privilege(:'runtime_role', c.oid, 'REFERENCES') END AS effective_references,
       CASE WHEN c.relkind = 'S' THEN false
            ELSE has_table_privilege(:'runtime_role', c.oid, 'TRIGGER') END AS effective_trigger
FROM pg_catalog.pg_class c
JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname NOT IN ('information_schema')
  AND n.nspname NOT LIKE 'pg_%'
  AND c.relkind IN ('r', 'p', 'v', 'm', 'f', 'S')
ORDER BY n.nspname, c.relname;

SELECT n.nspname AS schema_name, c.relname AS table_name, a.attname AS column_name,
       a.attacl::text AS acl,
       has_column_privilege(:'runtime_role', c.oid, a.attname, 'SELECT') AS effective_select,
       has_column_privilege(:'runtime_role', c.oid, a.attname, 'INSERT') AS effective_insert,
       has_column_privilege(:'runtime_role', c.oid, a.attname, 'UPDATE') AS effective_update,
       has_column_privilege(:'runtime_role', c.oid, a.attname, 'REFERENCES') AS effective_references
FROM pg_catalog.pg_attribute a
JOIN pg_catalog.pg_class c ON c.oid = a.attrelid
JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname NOT IN ('information_schema')
  AND n.nspname NOT LIKE 'pg_%'
  AND c.relkind IN ('r', 'p', 'v', 'm', 'f')
  AND a.attnum > 0
  AND NOT a.attisdropped
  AND a.attacl IS NOT NULL
ORDER BY n.nspname, c.relname, a.attnum;

SELECT n.nspname AS schema_name, p.proname AS function_name,
       pg_catalog.pg_get_function_identity_arguments(p.oid) AS identity_arguments,
       pg_catalog.pg_get_userbyid(p.proowner) AS owner, p.prosecdef AS security_definer,
       (SELECT string_agg(cfg, ',')
        FROM unnest(COALESCE(p.proconfig, ARRAY[]::text[])) cfg
        WHERE cfg LIKE 'search_path=%') AS search_path_settings,
       p.proacl::text AS acl,
       has_function_privilege(:'runtime_role', p.oid, 'EXECUTE') AS effective_execute
FROM pg_catalog.pg_proc p
JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
WHERE n.nspname NOT IN ('information_schema')
  AND n.nspname NOT LIKE 'pg_%'
ORDER BY n.nspname, p.proname, identity_arguments;

SELECT pg_catalog.pg_get_userbyid(d.defaclrole) AS grantor_role,
       COALESCE(n.nspname, '<all schemas>') AS schema_name,
       d.defaclobjtype AS object_type, d.defaclacl::text AS default_acl
FROM pg_catalog.pg_default_acl d
LEFT JOIN pg_catalog.pg_namespace n ON n.oid = d.defaclnamespace
ORDER BY grantor_role, schema_name, object_type;

SELECT n.nspname AS schema_name, c.relname AS table_name, p.polname AS policy_name,
       p.polcmd AS command, p.polpermissive AS permissive, p.polroles::text AS roles,
       pg_catalog.pg_get_expr(p.polqual, p.polrelid) AS using_expression,
       pg_catalog.pg_get_expr(p.polwithcheck, p.polrelid) AS check_expression
FROM pg_catalog.pg_policy p
JOIN pg_catalog.pg_class c ON c.oid = p.polrelid
JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname NOT IN ('information_schema')
  AND n.nspname NOT LIKE 'pg_%'
ORDER BY n.nspname, c.relname, p.polname;

SELECT n.nspname AS schema_name, c.relname AS table_name, t.tgname AS trigger_name,
       t.tgenabled AS enabled, t.tgisinternal AS internal,
       t.tgdeferrable AS deferrable, t.tginitdeferred AS initially_deferred,
       pg_catalog.pg_get_triggerdef(t.oid, true) AS trigger_definition,
       p.proname AS function_name, pg_catalog.pg_get_userbyid(p.proowner) AS function_owner,
       p.prosecdef AS function_security_definer,
       (SELECT string_agg(cfg, ',')
        FROM unnest(COALESCE(p.proconfig, ARRAY[]::text[])) cfg
        WHERE cfg LIKE 'search_path=%') AS function_search_path
FROM pg_catalog.pg_trigger t
JOIN pg_catalog.pg_class c ON c.oid = t.tgrelid
JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
JOIN pg_catalog.pg_proc p ON p.oid = t.tgfoid
WHERE n.nspname NOT IN ('information_schema')
  AND n.nspname NOT LIKE 'pg_%'
ORDER BY n.nspname, c.relname, t.tgname;

SELECT n.nspname AS schema_name, c.relname AS table_name, con.conname AS constraint_name,
       pg_catalog.pg_get_constraintdef(con.oid, true) AS definition,
       CASE con.confdeltype WHEN 'c' THEN 'CASCADE' WHEN 'n' THEN 'SET NULL'
            WHEN 'd' THEN 'SET DEFAULT' WHEN 'r' THEN 'RESTRICT' WHEN 'a' THEN 'NO ACTION'
            ELSE NULL END AS on_delete,
       CASE con.confupdtype WHEN 'c' THEN 'CASCADE' WHEN 'n' THEN 'SET NULL'
            WHEN 'd' THEN 'SET DEFAULT' WHEN 'r' THEN 'RESTRICT' WHEN 'a' THEN 'NO ACTION'
            ELSE NULL END AS on_update,
       con.condeferrable AS deferrable, con.condeferred AS initially_deferred
FROM pg_catalog.pg_constraint con
JOIN pg_catalog.pg_class c ON c.oid = con.conrelid
JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
WHERE con.contype = 'f'
  AND n.nspname NOT IN ('information_schema')
  AND n.nspname NOT LIKE 'pg_%'
ORDER BY n.nspname, c.relname, con.conname;

ROLLBACK;
