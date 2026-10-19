-- Run with psql only after backing up the intended database and reviewing V17/V18.
-- This script deliberately does not baseline, repair, or populate Flyway history.
\set ON_ERROR_STOP on
BEGIN;
SET LOCAL search_path = public;
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';
SELECT pg_advisory_xact_lock(hashtext('hsmibot-authorization-v17-v18'));
LOCK TABLE account, house, house_member, workflow, mission IN SHARE ROW EXCLUSIVE MODE;
DO $$
BEGIN
 IF EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema='public' AND table_name='account' AND column_name='system_role') THEN
  RAISE EXCEPTION 'system_role already exists; inspect migration state instead of rerunning this upgrade';
 END IF;
 IF EXISTS(SELECT 1 FROM house h WHERE
    (SELECT count(*) FROM house_member m WHERE m.house_id=h.house_id AND m.role='OWNER' AND m.status='ACTIVE')<>1
    OR NOT EXISTS(SELECT 1 FROM house_member m WHERE m.house_id=h.house_id AND m.account_id=h.owner_account_id AND m.role='OWNER' AND m.status='ACTIVE')) THEN
  RAISE EXCEPTION 'Inconsistent House ownership; explicit reconciliation is required';
 END IF;
END $$;
\ir ../src/main/resources/db/migration/V17__system_roles_and_house_authorization.sql
\ir ../src/main/resources/db/migration/V18__shared_workflow_library_and_bindings.sql
COMMIT;
SELECT system_role,count(*) AS accounts FROM public.account GROUP BY system_role;
