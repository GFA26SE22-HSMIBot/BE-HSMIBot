-- Additive extension to Account/HouseMember/House; never infer an ADMIN from legacy data.
ALTER TABLE account ADD COLUMN system_role varchar(16) NOT NULL DEFAULT 'USER';
ALTER TABLE account ADD CONSTRAINT ck_account_system_role CHECK(system_role IN ('USER','ADMIN'));
CREATE INDEX ix_account_system_role ON account(system_role);

-- Account row locks serialize role changes against membership inserts/updates.
CREATE FUNCTION enforce_user_house_membership() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE account_role varchar;
BEGIN
 IF NEW.account_id IS NOT NULL THEN
  SELECT system_role INTO account_role FROM account WHERE account_id=NEW.account_id FOR UPDATE;
  IF account_role <> 'USER' THEN RAISE EXCEPTION 'ADMIN cannot have House membership'; END IF;
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER member_system_role_guard BEFORE INSERT OR UPDATE ON house_member
 FOR EACH ROW EXECUTE FUNCTION enforce_user_house_membership();
CREATE FUNCTION enforce_admin_without_house() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF NEW.system_role='ADMIN' AND (EXISTS(SELECT 1 FROM house_member WHERE account_id=NEW.account_id)
   OR EXISTS(SELECT 1 FROM house WHERE owner_account_id=NEW.account_id)) THEN
   RAISE EXCEPTION 'ADMIN cannot own or join a House';
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER account_house_role_guard BEFORE UPDATE OF system_role ON account
 FOR EACH ROW EXECUTE FUNCTION enforce_admin_without_house();

CREATE TABLE security_audit_event (
 event_id uuid PRIMARY KEY, actor_account_id bigint REFERENCES account(account_id),
 action varchar(255) NOT NULL,target_type varchar(255) NOT NULL,target_id varchar(255) NOT NULL,
 outcome varchar(255) NOT NULL, reason varchar(1000),occurred_at timestamptz NOT NULL,correlation_id varchar(64)
);
CREATE INDEX ix_security_audit_time ON security_audit_event(occurred_at DESC);
CREATE FUNCTION protect_security_audit() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Security audit is append-only'; END $$;
CREATE TRIGGER security_audit_immutable BEFORE UPDATE OR DELETE ON security_audit_event
 FOR EACH ROW EXECUTE FUNCTION protect_security_audit();

CREATE TABLE house_access_policy (
 house_id bigint PRIMARY KEY REFERENCES house(house_id),
 member_live_view_enabled boolean NOT NULL DEFAULT false,
 member_history_enabled boolean NOT NULL DEFAULT false,
 member_media_enabled boolean NOT NULL DEFAULT false,
 revision bigint NOT NULL DEFAULT 0
);
INSERT INTO house_access_policy(house_id) SELECT house_id FROM house;
CREATE TABLE reauthentication (
 token_hash varchar(64) PRIMARY KEY,account_id bigint NOT NULL REFERENCES account(account_id),
 expires_at timestamptz NOT NULL,consumed_at timestamptz
);
CREATE INDEX ix_reauthentication_expiry ON reauthentication(expires_at);
CREATE TABLE ownership_request (
 request_id uuid PRIMARY KEY,house_id bigint NOT NULL REFERENCES house(house_id),
 from_account_id bigint NOT NULL REFERENCES account(account_id),
 target_member_id bigint NOT NULL,
 kind varchar(255) NOT NULL CHECK(kind IN ('TRANSFER','RECOVERY')),
 status varchar(255) NOT NULL CHECK(status IN ('PENDING','ACCEPTED','CANCELLED','EXPIRED')),
 initiated_by_account_id bigint NOT NULL REFERENCES account(account_id),
 approved_by_account_id bigint REFERENCES account(account_id),
 reason varchar(1000),evidence_reference varchar(255),
 created_at timestamptz NOT NULL,expires_at timestamptz NOT NULL,resolved_at timestamptz,
 FOREIGN KEY(house_id,target_member_id) REFERENCES house_member(house_id,house_member_id),
 CHECK(expires_at>created_at),
 CHECK(kind<>'RECOVERY' OR (reason IS NOT NULL AND evidence_reference IS NOT NULL)),
 CHECK(approved_by_account_id IS NULL OR approved_by_account_id<>initiated_by_account_id)
);
CREATE UNIQUE INDEX uq_pending_ownership_request ON ownership_request(house_id) WHERE status='PENDING';
CREATE TABLE system_setting (
 setting_key varchar(100) PRIMARY KEY,setting_value varchar(1000) NOT NULL,revision bigint NOT NULL DEFAULT 0,
 CHECK(setting_key IN ('maintenance.message'))
);
