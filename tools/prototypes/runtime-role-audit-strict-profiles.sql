\set ON_ERROR_STOP on

-- Disposable PostgreSQL only. Keep runtime-role-audit-profiles.sql as the baseline.
-- Select exactly one runtime membership with -v column_limited=1 or -v guarded=1.
DO $$
BEGIN
    CREATE ROLE hsmibot_runtime_column_limited NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
EXCEPTION WHEN duplicate_object THEN NULL;
END
$$;
DO $$
BEGIN
    CREATE ROLE hsmibot_runtime_guarded NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
EXCEPTION WHEN duplicate_object THEN NULL;
END
$$;
DO $$
BEGIN
    CREATE ROLE hsmibot_storage_receipt_issuer NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
EXCEPTION WHEN duplicate_object THEN NULL;
END
$$;

REVOKE hsmibot_runtime_adversarial FROM hsmibot_runtime_login;
REVOKE hsmibot_runtime_candidate FROM hsmibot_runtime_login;
REVOKE hsmibot_runtime_column_limited FROM hsmibot_runtime_login;
REVOKE hsmibot_runtime_guarded FROM hsmibot_runtime_login;
REVOKE hsmibot_storage_receipt_issuer FROM hsmibot_runtime_login;
\if :{?column_limited}
GRANT hsmibot_runtime_column_limited TO hsmibot_runtime_login WITH INHERIT TRUE, SET FALSE;
\endif
\if :{?guarded}
GRANT hsmibot_runtime_guarded TO hsmibot_runtime_login WITH INHERIT TRUE, SET FALSE;
\endif

GRANT USAGE ON SCHEMA public TO hsmibot_runtime_column_limited, hsmibot_runtime_guarded;
GRANT SELECT ON TABLE public.media_storage_operation, public.media_quota_reservation, public.media_quota_account
    TO hsmibot_runtime_column_limited, hsmibot_runtime_guarded;
GRANT SELECT ON TABLE public.media TO hsmibot_runtime_guarded;

GRANT INSERT (
    operation_id, media_id, generation, attempt_token, operation_type, object_key, staging_token,
    status, created_at, updated_at
) ON TABLE public.media_storage_operation TO hsmibot_runtime_column_limited;
GRANT UPDATE (
    status, expected_size, expected_sha256, content_type, journal_generation, journal_sequence,
    receipt_sha256, accounting_status, updated_at, completed_at, accounting_applied_at
) ON TABLE public.media_storage_operation TO hsmibot_runtime_column_limited;

GRANT INSERT (
    operation_id, account_id, spool_bytes, staging_bytes, status, created_at, updated_at
) ON TABLE public.media_quota_reservation TO hsmibot_runtime_column_limited;
GRANT UPDATE (staging_bytes, status, updated_at)
    ON TABLE public.media_quota_reservation TO hsmibot_runtime_column_limited;
GRANT UPDATE (reserved_bytes, published_bytes, updated_at)
    ON TABLE public.media_quota_account TO hsmibot_runtime_column_limited;

SET ROLE hsmibot_owner;
CREATE TABLE IF NOT EXISTS public.p03_storage_verification_receipt (
    operation_id uuid PRIMARY KEY REFERENCES public.media_storage_operation(operation_id),
    generation bigint NOT NULL CHECK (generation > 0),
    attempt_token uuid NOT NULL,
    object_key varchar(512) NOT NULL,
    verified_size bigint NOT NULL CHECK (verified_size >= 0),
    verified_sha256 varchar(64) NOT NULL CHECK (verified_sha256 ~ '^[0-9a-f]{64}$'),
    verified_content_type varchar(128) NOT NULL CHECK (verified_content_type <> ''),
    verified_at timestamp(6) NOT NULL,
    UNIQUE (operation_id, generation, attempt_token)
);

CREATE OR REPLACE FUNCTION public.p03_guarded_finalize_upload(
    p_media_id bigint,
    p_operation_id uuid,
    p_generation bigint,
    p_attempt_token uuid
) RETURNS boolean
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
AS $$
DECLARE
    v_media_status text;
    v_media_key text;
    v_media_content_type text;
    v_media_size bigint;
    v_media_sha256 text;
    v_operation_status text;
    v_accounting_status text;
    v_operation_key text;
    v_expected_size bigint;
    v_expected_sha256 text;
    v_expected_content_type text;
    v_verified_size bigint;
    v_verified_sha256 text;
    v_verified_content_type text;
    v_account_id varchar(64);
    v_spool_bytes bigint;
    v_staging_bytes bigint;
    v_reservation_status varchar(8);
    v_max_bytes bigint;
    v_published_bytes bigint;
    v_reserved_bytes bigint;
    v_now timestamp(6) := timezone('UTC', transaction_timestamp());
BEGIN
    SELECT upload_status, object_key, mime_type, file_size, storage_sha256
      INTO v_media_status, v_media_key, v_media_content_type, v_media_size, v_media_sha256
      FROM public.media
     WHERE media_id = p_media_id
     FOR UPDATE;
    IF NOT FOUND THEN
        RETURN false;
    END IF;

    SELECT status, accounting_status, object_key, expected_size, expected_sha256, content_type
      INTO v_operation_status, v_accounting_status, v_operation_key, v_expected_size, v_expected_sha256, v_expected_content_type
      FROM public.media_storage_operation
     WHERE operation_id = p_operation_id
       AND media_id = p_media_id
       AND generation = p_generation
       AND attempt_token = p_attempt_token
       AND operation_type = 'UPLOAD'
     FOR UPDATE;
    IF NOT FOUND THEN
        RETURN false;
    END IF;

    SELECT verified_size, verified_sha256, verified_content_type
      INTO v_verified_size, v_verified_sha256, v_verified_content_type
      FROM public.p03_storage_verification_receipt
     WHERE operation_id = p_operation_id
       AND generation = p_generation
       AND attempt_token = p_attempt_token
       AND object_key = v_operation_key
     FOR UPDATE;
    IF NOT FOUND OR v_verified_size <> v_expected_size
       OR v_verified_sha256 <> v_expected_sha256
       OR v_verified_content_type <> v_expected_content_type THEN
        RETURN false;
    END IF;

    IF v_operation_status = 'FINALIZED' AND v_accounting_status = 'APPLIED' THEN
        RETURN v_media_status = 'AVAILABLE'
           AND v_media_key = v_operation_key
           AND v_media_content_type = v_verified_content_type
           AND v_media_size = v_verified_size
           AND v_media_sha256 = v_verified_sha256;
    END IF;
    IF v_operation_status <> 'PREPARED' OR v_accounting_status <> 'PENDING'
       OR (v_media_status IS NOT NULL AND v_media_status NOT IN ('PENDING','UPLOADING','FAILED'))
       OR (v_media_key IS NOT NULL AND v_media_key <> v_operation_key) THEN
        RETURN false;
    END IF;

    SELECT account_id
      INTO v_account_id
      FROM public.media_quota_reservation
     WHERE operation_id = p_operation_id;
    IF NOT FOUND THEN
        RETURN false;
    END IF;

    SELECT max_bytes, published_bytes, reserved_bytes
      INTO v_max_bytes, v_published_bytes, v_reserved_bytes
      FROM public.media_quota_account
     WHERE account_id = v_account_id
     FOR UPDATE;
    IF NOT FOUND THEN
        RETURN false;
    END IF;

    SELECT spool_bytes, staging_bytes, status
      INTO v_spool_bytes, v_staging_bytes, v_reservation_status
      FROM public.media_quota_reservation
     WHERE operation_id = p_operation_id
       AND account_id = v_account_id
     FOR UPDATE;
    IF NOT FOUND OR v_reservation_status <> 'HELD' OR v_staging_bytes < v_verified_size
       OR v_reserved_bytes < v_staging_bytes
       OR v_verified_size > v_max_bytes - v_published_bytes - (v_reserved_bytes - v_staging_bytes) THEN
        RETURN false;
    END IF;

    UPDATE public.media_quota_account
       SET reserved_bytes = reserved_bytes - v_staging_bytes,
           published_bytes = published_bytes + v_verified_size,
           updated_at = v_now
     WHERE account_id = v_account_id;
    UPDATE public.media_quota_reservation
       SET staging_bytes = 0,
           status = CASE WHEN v_spool_bytes = 0 THEN 'RELEASED' ELSE 'HELD' END,
           updated_at = v_now
     WHERE operation_id = p_operation_id
       AND account_id = v_account_id;
    UPDATE public.media
       SET object_key = v_operation_key,
           mime_type = v_verified_content_type,
           file_size = v_verified_size,
           storage_provider = 'LOCAL_VPS',
           storage_sha256 = v_verified_sha256,
           storage_size_bytes = v_verified_size,
           upload_status = 'AVAILABLE',
           upload_error = NULL,
           uploaded_at = v_now
     WHERE media_id = p_media_id
       AND COALESCE(upload_status, 'PENDING') IN ('PENDING','UPLOADING','FAILED')
       AND (object_key IS NULL OR object_key = v_operation_key);
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Media changed while guarded finalization held its row lock';
    END IF;
    UPDATE public.media_storage_operation
       SET status = 'FINALIZED',
           accounting_status = 'APPLIED',
           updated_at = v_now,
           completed_at = v_now,
           accounting_applied_at = v_now
     WHERE operation_id = p_operation_id
       AND media_id = p_media_id
       AND generation = p_generation
       AND attempt_token = p_attempt_token
       AND status = 'PREPARED'
       AND accounting_status = 'PENDING';
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Operation changed while guarded finalization held its row lock';
    END IF;
    RETURN true;
END
$$;
RESET ROLE;

GRANT INSERT (
    operation_id, generation, attempt_token, object_key, verified_size, verified_sha256,
    verified_content_type, verified_at
) ON TABLE public.p03_storage_verification_receipt TO hsmibot_storage_receipt_issuer;
REVOKE ALL ON TABLE public.p03_storage_verification_receipt
    FROM PUBLIC, hsmibot_runtime_column_limited, hsmibot_runtime_guarded, hsmibot_runtime_login;
REVOKE ALL ON FUNCTION public.p03_guarded_finalize_upload(bigint,uuid,bigint,uuid)
    FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.p03_guarded_finalize_upload(bigint,uuid,bigint,uuid)
    TO hsmibot_runtime_guarded;
