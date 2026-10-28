CREATE TABLE IF NOT EXISTS ownership_request (
    request_id uuid PRIMARY KEY,
    house_id bigint NOT NULL REFERENCES house(house_id),
    from_account_id bigint NOT NULL REFERENCES account(account_id),
    target_member_id bigint NOT NULL,
    kind varchar(255) NOT NULL CHECK(kind IN ('TRANSFER','RECOVERY')),
    status varchar(255) NOT NULL CHECK(status IN ('PENDING','ACCEPTED','CANCELLED','EXPIRED')),
    initiated_by_account_id bigint NOT NULL REFERENCES account(account_id),
    approved_by_account_id bigint REFERENCES account(account_id),
    reason varchar(1000), evidence_reference varchar(255),
    created_at timestamptz NOT NULL, expires_at timestamptz NOT NULL,
    resolved_at timestamptz,
    CHECK(expires_at > created_at),
    CHECK(kind <> 'RECOVERY' OR (reason IS NOT NULL AND evidence_reference IS NOT NULL)),
    CHECK(approved_by_account_id IS NULL OR approved_by_account_id <> initiated_by_account_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_pending_ownership_request
    ON ownership_request(house_id) WHERE status='PENDING';
