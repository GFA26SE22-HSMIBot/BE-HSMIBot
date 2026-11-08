\set ON_ERROR_STOP on

-- Disposable PostgreSQL only. Run after V58 and runtime-role-audit-strict-profiles.sql -v guarded=1.
-- Uses isolated fixture rows and removes them after the probes.
SELECT (
    p.prosecdef
    AND p.proowner = 'hsmibot_owner'::regrole
    AND 'search_path=pg_catalog' = ANY(p.proconfig)
    AND pg_catalog.pg_get_function_arguments(p.oid) =
        'p_media_id bigint, p_operation_id uuid, p_generation bigint, p_attempt_token uuid'
    AND pg_catalog.has_function_privilege('hsmibot_runtime_login', p.oid, 'EXECUTE')
    AND NOT EXISTS (
        SELECT 1
        FROM pg_catalog.aclexplode(COALESCE(p.proacl, pg_catalog.acldefault('f', p.proowner))) acl
        WHERE acl.grantee = 0 AND acl.privilege_type = 'EXECUTE'
    )
) AS passed
FROM pg_catalog.pg_proc p
WHERE p.oid = 'public.p03_guarded_finalize_upload(bigint,uuid,bigint,uuid)'::regprocedure
\gset definition_
\if :definition_passed
\else
\echo guarded function owner, signature, ACL, or search_path is unsafe
\quit 1
\endif
BEGIN;
SET ROLE hsmibot_owner;
SELECT gen_random_uuid() AS operation_id \gset p03_
SELECT gen_random_uuid() AS attempt_token \gset p03_
SELECT gen_random_uuid() AS staging_token \gset p03_
SELECT gen_random_uuid()::text AS account_id \gset p03_
SELECT gen_random_uuid() AS operation_id \gset mismatch_
SELECT gen_random_uuid() AS attempt_token \gset mismatch_
SELECT gen_random_uuid() AS staging_token \gset mismatch_
SELECT gen_random_uuid() AS operation_id \gset missing_
SELECT gen_random_uuid() AS attempt_token \gset missing_
SELECT gen_random_uuid() AS staging_token \gset missing_

INSERT INTO public.media(upload_status) VALUES ('UPLOADING') RETURNING media_id \gset p03_
INSERT INTO public.media_storage_operation(
    operation_id, media_id, generation, attempt_token, operation_type, object_key, staging_token,
    status, accounting_status, expected_size, expected_sha256, content_type, created_at, updated_at
) VALUES (
    :'p03_operation_id', :p03_media_id, 1, :'p03_attempt_token',
    'UPLOAD', 'objects/p03-test-1', :'p03_staging_token', 'PREPARED', 'PENDING',
    42, repeat('a',64), 'application/octet-stream', timezone('UTC', now()), timezone('UTC', now())
);
INSERT INTO public.media_quota_account(account_id, max_bytes, published_bytes, reserved_bytes, updated_at)
VALUES (:'p03_account_id', 1000, 0, 100, timezone('UTC', now()));
INSERT INTO public.media_quota_reservation(
    operation_id, account_id, spool_bytes, staging_bytes, status, created_at, updated_at
) VALUES (
    :'p03_operation_id', :'p03_account_id', 0, 100, 'HELD',
    timezone('UTC', now()), timezone('UTC', now())
);

INSERT INTO public.media(upload_status) VALUES ('UPLOADING') RETURNING media_id \gset mismatch_
INSERT INTO public.media_storage_operation(
    operation_id, media_id, generation, attempt_token, operation_type, object_key, staging_token,
    status, accounting_status, expected_size, expected_sha256, content_type, created_at, updated_at
) VALUES (
    :'mismatch_operation_id', :mismatch_media_id, 1, :'mismatch_attempt_token',
    'UPLOAD', 'objects/p03-test-2', :'mismatch_staging_token', 'PREPARED', 'PENDING',
    24, repeat('b',64), 'application/octet-stream', timezone('UTC', now()), timezone('UTC', now())
);
INSERT INTO public.media_quota_reservation(
    operation_id, account_id, spool_bytes, staging_bytes, status, created_at, updated_at
) VALUES (
    :'mismatch_operation_id', :'p03_account_id', 0, 0, 'HELD',
    timezone('UTC', now()), timezone('UTC', now())
);
UPDATE public.media_quota_account SET reserved_bytes = 100 WHERE account_id = :'p03_account_id';

INSERT INTO public.media(upload_status) VALUES ('UPLOADING') RETURNING media_id \gset missing_
INSERT INTO public.media_storage_operation(
    operation_id, media_id, generation, attempt_token, operation_type, object_key, staging_token,
    status, accounting_status, expected_size, expected_sha256, content_type, created_at, updated_at
) VALUES (
    :'missing_operation_id', :missing_media_id, 1, :'missing_attempt_token',
    'UPLOAD', 'objects/p03-test-missing', :'missing_staging_token', 'PREPARED', 'PENDING',
    16, repeat('d',64), 'application/octet-stream', timezone('UTC', now()), timezone('UTC', now())
);
INSERT INTO public.media_quota_reservation(
    operation_id, account_id, spool_bytes, staging_bytes, status, created_at, updated_at
) VALUES (
    :'missing_operation_id', :'p03_account_id', 0, 0, 'HELD',
    timezone('UTC', now()), timezone('UTC', now())
);
RESET ROLE;

SET ROLE hsmibot_storage_receipt_issuer;
INSERT INTO public.p03_storage_verification_receipt(
    operation_id, generation, attempt_token, object_key, verified_size, verified_sha256,
    verified_content_type, verified_at
) VALUES
    (:'p03_operation_id', 1, :'p03_attempt_token',
     'objects/p03-test-1', 42, repeat('a',64), 'application/octet-stream', timezone('UTC', now())),
    (:'mismatch_operation_id', 1, :'mismatch_attempt_token',
     'objects/p03-test-2', 24, repeat('c',64), 'application/octet-stream', timezone('UTC', now()));
RESET ROLE;

COMMIT;
SET ROLE hsmibot_runtime_login;

-- Roll back a successful transaction, then retry in a new transaction.
BEGIN;
SELECT public.p03_guarded_finalize_upload(
    :p03_media_id, :'p03_operation_id', 1, :'p03_attempt_token'
) AS result \gset first_attempt_
\if :first_attempt_result
\else
\echo initial finalization did not succeed
\quit 1
\endif
ROLLBACK;
BEGIN;
SELECT (
    SELECT m.upload_status = 'UPLOADING'
       AND o.status = 'PREPARED'
       AND q.published_bytes = 0
       AND q.reserved_bytes = 100
    FROM public.media m
    JOIN public.media_storage_operation o ON o.media_id = m.media_id
    JOIN public.media_quota_reservation r ON r.operation_id = o.operation_id
    JOIN public.media_quota_account q ON q.account_id = r.account_id
    WHERE m.media_id = :p03_media_id
) AS passed \gset rollback_state_
\if :rollback_state_passed
\else
\echo rollback did not restore the pending state and quota
\quit 1
\endif
SELECT public.p03_guarded_finalize_upload(
    :p03_media_id, :'p03_operation_id', 1, :'p03_attempt_token'
) AS result \gset retry_
\if :retry_result
\else
\echo finalization retry did not succeed
\quit 1
\endif
SELECT public.p03_guarded_finalize_upload(
    :p03_media_id, :'p03_operation_id', 1, :'p03_attempt_token'
) AS result \gset duplicate_
\if :duplicate_result
\else
\echo duplicate finalization was not idempotent
\quit 1
\endif
SELECT (
    SELECT m.upload_status = 'AVAILABLE'
       AND m.storage_sha256 = repeat('a',64)
       AND o.status = 'FINALIZED'
       AND q.published_bytes = 42
       AND q.reserved_bytes = 0
    FROM public.media m
    JOIN public.media_storage_operation o ON o.media_id = m.media_id
    JOIN public.media_quota_reservation r ON r.operation_id = o.operation_id
    JOIN public.media_quota_account q ON q.account_id = r.account_id
    WHERE m.media_id = :p03_media_id
) AS passed \gset finalized_state_
\if :finalized_state_passed
\else
\echo finalized ledger or quota state is inconsistent
\quit 1
\endif

-- A receipt mismatch and a missing receipt must fail without changing ledger state.
SELECT public.p03_guarded_finalize_upload(
    :mismatch_media_id, :'mismatch_operation_id', 1, :'mismatch_attempt_token'
) AS result \gset mismatch_
\if :mismatch_result
\echo mismatched storage evidence was accepted
\quit 1
\endif
SELECT public.p03_guarded_finalize_upload(
    :missing_media_id, :'missing_operation_id', 1, :'missing_attempt_token'
) AS result \gset missing_receipt_
\if :missing_receipt_result
\echo missing storage evidence was accepted
\quit 1
\endif
SELECT (
    SELECT m.upload_status = 'UPLOADING'
       AND o.status = 'PREPARED'
       AND q.published_bytes = 42
       AND q.reserved_bytes = 0
    FROM public.media m
    JOIN public.media_storage_operation o ON o.media_id = m.media_id
    JOIN public.media_quota_reservation r ON r.operation_id = o.operation_id
    JOIN public.media_quota_account q ON q.account_id = r.account_id
    WHERE m.media_id = :mismatch_media_id
) AS passed \gset mismatch_state_
\if :mismatch_state_passed
\else
\echo rejected finalization changed media or quota state
\quit 1
\endif

-- The guarded role cannot create receipts or bypass the transition function with direct DML.
DO $test$
BEGIN
    BEGIN
        INSERT INTO public.p03_storage_verification_receipt(
            operation_id, generation, attempt_token, object_key, verified_size, verified_sha256,
            verified_content_type, verified_at
        ) VALUES (
            gen_random_uuid(), 1, gen_random_uuid(),
            'objects/forged', 1, repeat('a',64), 'application/octet-stream', timezone('UTC', now())
        );
    EXCEPTION WHEN insufficient_privilege THEN
        RETURN;
    END;
    RAISE EXCEPTION 'guarded runtime unexpectedly inserted a storage receipt';
END
$test$;
DO $test$
BEGIN
    BEGIN
        UPDATE public.media_storage_operation SET status = 'ABORTED'
        WHERE object_key = 'objects/p03-test-1';
    EXCEPTION WHEN insufficient_privilege THEN
        RETURN;
    END;
    RAISE EXCEPTION 'guarded runtime unexpectedly updated the operation ledger';
END
$test$;
DO $test$
BEGIN
    BEGIN
        UPDATE public.media SET upload_status = 'DELETED'
        WHERE object_key = 'objects/p03-test-1';
    EXCEPTION WHEN insufficient_privilege THEN
        RETURN;
    END;
    RAISE EXCEPTION 'guarded runtime unexpectedly updated Media directly';
END
$test$;

-- Caller search_path and temporary relation names must not shadow the definer's table references.
CREATE TEMP TABLE p03_storage_verification_receipt(operation_id uuid);
SET search_path = pg_temp, public;
SELECT public.p03_guarded_finalize_upload(
    :p03_media_id, :'p03_operation_id', 1, :'p03_attempt_token'
) AS result \gset shadowed_relation_
\if :shadowed_relation_result
\else
\echo a caller temp relation shadowed guarded table references
\quit 1
\endif

RESET ROLE;
COMMIT;
SET ROLE hsmibot_owner;
DELETE FROM public.p03_storage_verification_receipt
WHERE operation_id IN (:'p03_operation_id', :'mismatch_operation_id');
DELETE FROM public.media_quota_reservation
WHERE operation_id IN (:'p03_operation_id', :'mismatch_operation_id', :'missing_operation_id');
DELETE FROM public.media_storage_operation
WHERE operation_id IN (:'p03_operation_id', :'mismatch_operation_id', :'missing_operation_id');
DELETE FROM public.media_quota_account WHERE account_id = :'p03_account_id';
DELETE FROM public.media WHERE media_id IN (:p03_media_id, :mismatch_media_id, :missing_media_id);
RESET ROLE;
\echo guarded mutation probes passed; isolated fixtures removed
