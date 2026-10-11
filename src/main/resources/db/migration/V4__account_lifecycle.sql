-- Inspect legacy values before changing any account. Fail transactionally on unexpected data.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM account WHERE status IS NULL
        OR status NOT IN ('ACTIVE', 'SUSPENDED', 'INACTIVE', 'PENDING_VERIFICATION')) THEN
        RAISE EXCEPTION 'Account lifecycle migration requires review: unexpected account status';
    END IF;
    IF EXISTS (SELECT 1 FROM account WHERE status = 'PENDING_VERIFICATION' AND email_verified_at IS NOT NULL) THEN
        RAISE EXCEPTION 'Account lifecycle migration requires review: pending account already verified';
    END IF;
END $$;

ALTER TABLE account DROP CONSTRAINT ck_account_status;
UPDATE account SET status = CASE
    WHEN status = 'SUSPENDED' THEN 'INACTIVE'
    WHEN status = 'ACTIVE' AND email_verified_at IS NULL THEN 'PENDING_VERIFICATION'
    ELSE status END;

ALTER TABLE account ADD CONSTRAINT ck_account_status
    CHECK (status IN ('ACTIVE', 'INACTIVE', 'PENDING_VERIFICATION'));
ALTER TABLE account ADD CONSTRAINT ck_account_verification_state CHECK (
    status = 'INACTIVE'
    OR (status = 'ACTIVE' AND email_verified_at IS NOT NULL)
    OR (status = 'PENDING_VERIFICATION' AND email_verified_at IS NULL)
);
