\set ON_ERROR_STOP on
\if :{?confirm_runtime_clone}
\else
\echo Set confirm_runtime_clone=1 and run only against runtime_acl_clone.
\quit 3
\endif

SELECT current_database() = 'runtime_acl_clone'
   AND session_user = 'postgres'
   AND current_user = 'postgres'
   AND NOT (SELECT rolsuper FROM pg_catalog.pg_roles WHERE rolname = current_user)
   AND (SELECT rolbypassrls FROM pg_catalog.pg_roles WHERE rolname = current_user)
   AS safe_target
\gset
\if :safe_target
\else
\echo Refusing: database or runtime-role identity does not match the disposable clone.
\quit 3
\endif

BEGIN;
INSERT INTO public.media(upload_status) VALUES ('UPLOADING') RETURNING media_id \gset
SELECT gen_random_uuid() AS operation_id \gset
SELECT gen_random_uuid() AS attempt_token \gset
SELECT gen_random_uuid() AS staging_token \gset
SELECT gen_random_uuid()::text AS account_id \gset

INSERT INTO public.media_storage_operation(
    operation_id, media_id, generation, attempt_token, operation_type, object_key, staging_token,
    status, accounting_status, expected_size, expected_sha256, content_type, created_at, updated_at
) VALUES (
    :'operation_id', :media_id, 1, :'attempt_token', 'UPLOAD', 'objects/runtime-role-probe',
    :'staging_token', 'PREPARED', 'PENDING', 42, repeat('a', 64),
    'application/octet-stream', timezone('UTC', now()), timezone('UTC', now())
);
INSERT INTO public.media_quota_account(account_id, max_bytes, published_bytes, reserved_bytes, updated_at)
VALUES (:'account_id', 1000, 0, 100, timezone('UTC', now()));
INSERT INTO public.media_quota_reservation(
    operation_id, account_id, spool_bytes, staging_bytes, status, created_at, updated_at
) VALUES (
    :'operation_id', :'account_id', 0, 100, 'HELD', timezone('UTC', now()), timezone('UTC', now())
);

UPDATE public.media_storage_operation
SET status = 'ABORTED',
    completed_at = timezone('UTC', now()),
    updated_at = timezone('UTC', now())
WHERE operation_id = :'operation_id';
UPDATE public.media_quota_account
SET published_bytes = 42, reserved_bytes = 0, updated_at = timezone('UTC', now())
WHERE account_id = :'account_id';
COMMIT;

SELECT (
    o.status = 'ABORTED'
    AND o.accounting_status = 'PENDING'
    AND r.status = 'HELD'
    AND r.staging_bytes = 100
    AND q.published_bytes = 42
    AND q.reserved_bytes = 0
) AS bypass_reproduced
FROM public.media_storage_operation o
JOIN public.media_quota_reservation r USING (operation_id)
JOIN public.media_quota_account q USING (account_id)
WHERE o.operation_id = :'operation_id'
\gset
\if :bypass_reproduced
\echo Direct SQL committed an inconsistent operation/reservation/quota state as the non-superuser runtime role.
\else
\echo Expected direct-SQL invariant bypass was not reproduced.
\quit 1
\endif

BEGIN;
UPDATE public.media_quota_reservation
SET status = 'RELEASED', staging_bytes = 0, updated_at = timezone('UTC', now())
WHERE operation_id = :'operation_id';
UPDATE public.media
SET upload_status = 'AVAILABLE',
    object_key = 'objects/runtime-role-probe-missing',
    mime_type = 'application/octet-stream',
    file_size = 42,
    storage_provider = 'LOCAL_VPS',
    storage_sha256 = repeat('a', 64),
    storage_size_bytes = 42,
    uploaded_at = timezone('UTC', now())
WHERE media_id = :media_id;
COMMIT;

SELECT (
    m.upload_status = 'AVAILABLE'
    AND m.object_key = 'objects/runtime-role-probe-missing'
    AND o.status = 'ABORTED'
    AND r.status = 'RELEASED'
    AND r.staging_bytes = 0
    AND q.published_bytes = 42
    AND q.reserved_bytes = 0
) AS lifecycle_bypass_reproduced
FROM public.media m
JOIN public.media_storage_operation o ON o.media_id = m.media_id
JOIN public.media_quota_reservation r USING (operation_id)
JOIN public.media_quota_account q USING (account_id)
WHERE m.media_id = :media_id
\gset
\if :lifecycle_bypass_reproduced
\echo Direct SQL also fabricated AVAILABLE Media metadata and released its reservation without a canonical object or guarded receipt.
\else
\echo Expected Media/reservation direct-SQL bypass was not reproduced.
\quit 1
\endif

DELETE FROM public.media_quota_reservation WHERE operation_id = :'operation_id';
DELETE FROM public.media_storage_operation WHERE operation_id = :'operation_id';
DELETE FROM public.media_quota_account WHERE account_id = :'account_id';
DELETE FROM public.media WHERE media_id = :media_id;
\echo Synthetic probe rows removed.
