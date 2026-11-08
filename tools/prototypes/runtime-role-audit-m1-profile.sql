\set ON_ERROR_STOP on

-- PostgreSQL 17 disposable clone only. Requires -v confirm_m1_clone=1 and the
-- dedicated runtime_acl_m1_candidate database copied from the schema-only clone.
\if :{?confirm_m1_clone}
\else
\echo Refusing to configure roles without -v confirm_m1_clone=1
\quit 3
\endif

SELECT current_database() = 'runtime_acl_m1_candidate' AS confirmed_m1_database
\gset
\if :confirmed_m1_database
\else
\echo Refusing to configure roles outside runtime_acl_m1_candidate
\quit 3
\endif

CREATE ROLE hsmibot_owner
    NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS NOINHERIT;
CREATE ROLE hsmibot_migrator_login
    LOGIN NOINHERIT NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
CREATE ROLE hsmibot_runtime_login
    LOGIN INHERIT NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
CREATE ROLE hsmibot_runtime_guarded
    NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS NOINHERIT;
CREATE ROLE hsmibot_storage_receipt_issuer
    NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS NOINHERIT;
CREATE ROLE hsmibot_runtime_adversarial
    NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS NOINHERIT;
CREATE ROLE hsmibot_runtime_candidate
    NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS NOINHERIT;

GRANT hsmibot_owner TO hsmibot_migrator_login
    WITH ADMIN FALSE, INHERIT FALSE, SET TRUE;
GRANT hsmibot_runtime_guarded TO hsmibot_runtime_login
    WITH ADMIN FALSE, INHERIT TRUE, SET FALSE;

REVOKE CONNECT ON DATABASE runtime_acl_m1_candidate FROM PUBLIC;
GRANT CONNECT ON DATABASE runtime_acl_m1_candidate
    TO hsmibot_migrator_login, hsmibot_runtime_login;

REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO hsmibot_owner;
GRANT USAGE ON SCHEMA public
    TO hsmibot_runtime_login, hsmibot_runtime_guarded, hsmibot_storage_receipt_issuer;

ALTER TABLE public.media OWNER TO hsmibot_owner;
ALTER TABLE public.media_storage_operation OWNER TO hsmibot_owner;
ALTER TABLE public.media_quota_reservation OWNER TO hsmibot_owner;
ALTER TABLE public.media_quota_account OWNER TO hsmibot_owner;
ALTER TABLE public.media_upload_intent OWNER TO hsmibot_owner;
ALTER SEQUENCE public.media_media_id_seq OWNER TO hsmibot_owner;

REVOKE ALL ON TABLE
    public.media,
    public.media_storage_operation,
    public.media_quota_reservation,
    public.media_quota_account,
    public.media_upload_intent
FROM PUBLIC, hsmibot_runtime_login, hsmibot_runtime_guarded;
GRANT SELECT ON TABLE
    public.media,
    public.media_storage_operation,
    public.media_quota_reservation,
    public.media_quota_account,
    public.media_upload_intent
TO hsmibot_runtime_login;

REVOKE ALL ON SEQUENCE public.media_media_id_seq
    FROM PUBLIC, hsmibot_runtime_login, hsmibot_runtime_guarded;

REVOKE EXECUTE ON ALL FUNCTIONS IN SCHEMA public FROM PUBLIC;
REVOKE EXECUTE ON ALL FUNCTIONS IN SCHEMA public
    FROM hsmibot_runtime_login, hsmibot_runtime_guarded;

ALTER DEFAULT PRIVILEGES FOR ROLE hsmibot_owner IN SCHEMA public
    REVOKE ALL ON TABLES FROM PUBLIC;
ALTER DEFAULT PRIVILEGES FOR ROLE hsmibot_owner IN SCHEMA public
    REVOKE ALL ON SEQUENCES FROM PUBLIC;
ALTER DEFAULT PRIVILEGES FOR ROLE hsmibot_owner IN SCHEMA public
    REVOKE EXECUTE ON FUNCTIONS FROM PUBLIC;

-- Installs the existing non-production guarded-finalization prototype and
-- grants its single function through hsmibot_runtime_guarded.
\set guarded 1
\ir runtime-role-audit-strict-profiles.sql
