-- The baseline skipped the V5/V6 hardening while the legacy house tables were
-- empty. Complete only the empty-schema case; never infer ownership or members.
DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM house) OR EXISTS (SELECT 1 FROM house_member)
     OR EXISTS (SELECT 1 FROM away_mode) OR EXISTS (SELECT 1 FROM sensor_threshold) THEN
    RAISE EXCEPTION 'House migration requires review: existing data needs explicit conversion before V13';
  END IF;
END $$;

ALTER TABLE house_member ADD COLUMN IF NOT EXISTS display_name varchar(255);
ALTER TABLE house_member ADD COLUMN IF NOT EXISTS ended_at timestamptz;
ALTER TABLE house_member ADD COLUMN IF NOT EXISTS ended_by_account_id bigint REFERENCES account(account_id);
ALTER TABLE house ALTER COLUMN owner_account_id SET NOT NULL;
ALTER TABLE house ALTER COLUMN house_name SET NOT NULL;
ALTER TABLE house ALTER COLUMN status SET NOT NULL;
ALTER TABLE house_member ALTER COLUMN display_name SET NOT NULL;
ALTER TABLE house_member ALTER COLUMN house_id SET NOT NULL;
ALTER TABLE house_member ALTER COLUMN role SET NOT NULL;
ALTER TABLE house_member ALTER COLUMN status SET NOT NULL;

DO $$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_house_status') THEN
    ALTER TABLE house ADD CONSTRAINT ck_house_status CHECK(status='ACTIVE');
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_house_name') THEN
    ALTER TABLE house ADD CONSTRAINT ck_house_name CHECK(length(btrim(house_name)) > 0);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_member_role') THEN
    ALTER TABLE house_member ADD CONSTRAINT ck_member_role CHECK(role IN ('OWNER','MEMBER'));
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_member_status') THEN
    ALTER TABLE house_member ADD CONSTRAINT ck_member_status CHECK(status IN ('ACTIVE','LEFT','REMOVED'));
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_member_name') THEN
    ALTER TABLE house_member ADD CONSTRAINT ck_member_name CHECK(length(btrim(display_name))>0);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_owner_membership') THEN
    ALTER TABLE house_member ADD CONSTRAINT ck_owner_membership CHECK(role <> 'OWNER' OR (account_id IS NOT NULL AND status='ACTIVE'));
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'uq_house_member_scope') THEN
    ALTER TABLE house_member ADD CONSTRAINT uq_house_member_scope UNIQUE(house_id,house_member_id);
  END IF;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS uq_house_account ON house_member(house_id,account_id) WHERE account_id IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS uq_house_owner ON house_member(house_id) WHERE role='OWNER' AND status='ACTIVE';
CREATE INDEX IF NOT EXISTS ix_member_account_status ON house_member(account_id,status);

CREATE OR REPLACE FUNCTION check_house_owner() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE hid bigint; owner_id bigint;
BEGIN
  IF TG_TABLE_NAME='house' THEN hid:=COALESCE(NEW.house_id,OLD.house_id);
  ELSE
    IF TG_OP='UPDATE' AND OLD.house_id IS DISTINCT FROM NEW.house_id THEN
      RAISE EXCEPTION 'Moving a membership between houses is forbidden';
    END IF;
    hid:=COALESCE(NEW.house_id,OLD.house_id);
  END IF;
  SELECT owner_account_id INTO owner_id FROM house WHERE house_id=hid FOR UPDATE;
  IF FOUND AND ((SELECT count(*) FROM house_member WHERE house_id=hid AND role='OWNER' AND status='ACTIVE') <> 1
    OR NOT EXISTS (SELECT 1 FROM house_member WHERE house_id=hid AND account_id=owner_id AND role='OWNER' AND status='ACTIVE')) THEN
    RAISE EXCEPTION 'House must have exactly one active OWNER matching owner_account_id';
  END IF;
  RETURN NULL;
END $$;
DO $$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_trigger WHERE tgname='house_owner_check') THEN
    CREATE CONSTRAINT TRIGGER house_owner_check AFTER INSERT OR UPDATE ON house
      DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION check_house_owner();
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_trigger WHERE tgname='member_owner_check') THEN
    CREATE CONSTRAINT TRIGGER member_owner_check AFTER INSERT OR UPDATE OR DELETE ON house_member
      DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION check_house_owner();
  END IF;
END $$;

ALTER TABLE away_mode ALTER COLUMN house_id SET NOT NULL;
ALTER TABLE sensor_threshold ALTER COLUMN house_id SET NOT NULL;
ALTER TABLE sensor_threshold ALTER COLUMN metric SET NOT NULL;
ALTER TABLE sensor_threshold ALTER COLUMN unit SET NOT NULL;
ALTER TABLE sensor_threshold ALTER COLUMN warning_value SET NOT NULL;
ALTER TABLE sensor_threshold ALTER COLUMN critical_value SET NOT NULL;
DO $$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname='uq_away_house') THEN
    ALTER TABLE away_mode ADD CONSTRAINT uq_away_house UNIQUE(house_id);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname='ck_away_times') THEN
    ALTER TABLE away_mode ADD CONSTRAINT ck_away_times CHECK((start_time IS NULL AND end_time IS NULL) OR (start_time IS NOT NULL AND end_time IS NOT NULL AND start_time<>end_time));
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname='uq_threshold_metric') THEN
    ALTER TABLE sensor_threshold ADD CONSTRAINT uq_threshold_metric UNIQUE(house_id,metric);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname='ck_threshold_order') THEN
    ALTER TABLE sensor_threshold ADD CONSTRAINT ck_threshold_order CHECK(warning_value<critical_value);
  END IF;
END $$;

CREATE TABLE IF NOT EXISTS house_invitation (
  invitation_id bigint GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  house_id bigint NOT NULL REFERENCES house(house_id),
  invited_email varchar(255) NOT NULL,
  invited_by_member_id bigint NOT NULL,
  target_member_id bigint,
  status varchar(32) NOT NULL CHECK(status IN ('PENDING','ACCEPTED','REJECTED','REVOKED','EXPIRED')),
  email_delivery_status varchar(32) NOT NULL CHECK(email_delivery_status IN ('PENDING','SENT','FAILED')),
  expires_at timestamptz NOT NULL,
  accepted_at timestamptz,
  accepted_by_account_id bigint REFERENCES account(account_id),
  resolved_at timestamptz,
  last_email_attempt_at timestamptz,
  email_sent_at timestamptz,
  created_at timestamp(6),
  updated_at timestamp(6),
  CONSTRAINT fk_inviter_scope FOREIGN KEY(house_id,invited_by_member_id) REFERENCES house_member(house_id,house_member_id),
  CONSTRAINT fk_target_scope FOREIGN KEY(house_id,target_member_id) REFERENCES house_member(house_id,house_member_id),
  CONSTRAINT ck_invitation_email CHECK(invited_email=lower(btrim(invited_email)) AND length(invited_email)>0)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_pending_invitation_email ON house_invitation(house_id,invited_email) WHERE status='PENDING';
CREATE UNIQUE INDEX IF NOT EXISTS uq_pending_invitation_target ON house_invitation(target_member_id) WHERE status='PENDING' AND target_member_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS ix_invitation_recipient ON house_invitation(invited_email,status,expires_at);
