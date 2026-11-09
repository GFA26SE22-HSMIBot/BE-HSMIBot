-- Additive capture queue. Existing Event/Alert media and operation ledger are unchanged.
CREATE TABLE media_capture_request (
    request_id uuid PRIMARY KEY,
    house_id bigint NOT NULL REFERENCES house(house_id) ON DELETE RESTRICT,
    robot_id bigint NOT NULL REFERENCES robot(robot_id) ON DELETE RESTRICT,
    mode varchar(8) NOT NULL CHECK (mode IN ('SNAPSHOT','VIDEO')),
    duration_seconds integer,
    origin varchar(8) NOT NULL CHECK (origin IN ('USER','ROBOT')),
    status varchar(16) NOT NULL CHECK (status IN ('QUEUED','CAPTURING','LOCAL_READY','FAILED','CANCELED')),
    claim_token uuid UNIQUE,
    local_mime_type varchar(128),
    local_size_bytes bigint CHECK (local_size_bytes > 0),
    local_sha256 varchar(64) CHECK (local_sha256 ~ '^[0-9a-f]{64}$'),
    local_duration_seconds double precision,
    error_code varchar(80),
    created_at timestamp(6) NOT NULL,
    updated_at timestamp(6) NOT NULL,
    CONSTRAINT ck_capture_duration CHECK (
        (mode='SNAPSHOT' AND duration_seconds IS NULL) OR
        (mode='VIDEO' AND duration_seconds IS NOT NULL AND duration_seconds BETWEEN 1 AND 15)),
    CONSTRAINT ck_capture_claim CHECK (
        (status IN ('QUEUED','CANCELED') AND claim_token IS NULL) OR
        (status IN ('CAPTURING','LOCAL_READY','FAILED') AND claim_token IS NOT NULL)),
    CONSTRAINT ck_capture_manifest CHECK (
        (status='LOCAL_READY' AND local_mime_type IS NOT NULL AND local_size_bytes IS NOT NULL
            AND local_sha256 IS NOT NULL AND error_code IS NULL
            AND ((mode='SNAPSHOT' AND local_mime_type='image/jpeg' AND local_duration_seconds IS NULL)
                OR (mode='VIDEO' AND local_mime_type IN ('video/mp4','video/webm')
                    AND local_duration_seconds IS NOT NULL AND local_duration_seconds > 0 AND local_duration_seconds <= duration_seconds+1))) OR
        (status<>'LOCAL_READY' AND local_mime_type IS NULL AND local_size_bytes IS NULL
            AND local_sha256 IS NULL AND local_duration_seconds IS NULL)),
    CONSTRAINT ck_capture_error CHECK (
        (status='FAILED' AND error_code IS NOT NULL AND error_code ~ '^[A-Z][A-Z0-9_]{0,79}$') OR
        (status<>'FAILED' AND error_code IS NULL))
);
CREATE INDEX ix_capture_robot_queue ON media_capture_request(robot_id,house_id,created_at,request_id)
    WHERE status IN ('QUEUED','CAPTURING','LOCAL_READY');

ALTER TABLE media ADD COLUMN capture_request_id uuid UNIQUE
    REFERENCES media_capture_request(request_id) ON DELETE RESTRICT;
ALTER TABLE media ADD CONSTRAINT ck_media_capture_exclusive CHECK (
    capture_request_id IS NULL OR (mission_event_id IS NULL AND alert_id IS NULL));

CREATE FUNCTION guard_capture_request() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP='INSERT' THEN
        IF NEW.status <> 'QUEUED' THEN
            RAISE EXCEPTION 'Capture must begin QUEUED' USING ERRCODE='23514';
        END IF;
        -- Initial association is checked under the same House -> Robot order as the service.
        PERFORM 1 FROM house WHERE house_id=NEW.house_id AND status='ACTIVE' FOR SHARE;
        IF NOT FOUND THEN
            RAISE EXCEPTION 'Capture House is not active' USING ERRCODE='23514';
        END IF;
        PERFORM 1 FROM robot WHERE robot_id=NEW.robot_id AND house_id=NEW.house_id FOR SHARE;
        IF NOT FOUND THEN
            RAISE EXCEPTION 'Capture Robot does not belong to House' USING ERRCODE='23514';
        END IF;
        RETURN NEW;
    END IF;
    IF ROW(NEW.request_id,NEW.house_id,NEW.robot_id,NEW.mode,NEW.duration_seconds,NEW.origin,NEW.created_at)
        IS DISTINCT FROM ROW(OLD.request_id,OLD.house_id,OLD.robot_id,OLD.mode,OLD.duration_seconds,OLD.origin,OLD.created_at) THEN
        RAISE EXCEPTION 'Capture identity/ownership is immutable' USING ERRCODE='23514';
    END IF;
    IF OLD.claim_token IS NOT NULL AND NEW.claim_token IS DISTINCT FROM OLD.claim_token THEN
        RAISE EXCEPTION 'Capture claim is immutable' USING ERRCODE='23514';
    END IF;
    IF NEW.status <> OLD.status AND NOT (
        (OLD.status='QUEUED' AND NEW.status IN ('CAPTURING','CANCELED')) OR
        (OLD.status='CAPTURING' AND NEW.status IN ('LOCAL_READY','FAILED'))) THEN
        RAISE EXCEPTION 'Invalid capture transition' USING ERRCODE='23514';
    END IF;
    IF OLD.status IN ('LOCAL_READY','FAILED','CANCELED') AND
        ROW(NEW.local_mime_type,NEW.local_size_bytes,NEW.local_sha256,NEW.local_duration_seconds,NEW.error_code)
        IS DISTINCT FROM ROW(OLD.local_mime_type,OLD.local_size_bytes,OLD.local_sha256,OLD.local_duration_seconds,OLD.error_code) THEN
        RAISE EXCEPTION 'Capture result is immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER tr_capture_request_guard BEFORE INSERT OR UPDATE ON media_capture_request
    FOR EACH ROW EXECUTE FUNCTION guard_capture_request();

CREATE FUNCTION guard_media_capture_binding() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.capture_request_id IS DISTINCT FROM OLD.capture_request_id THEN
        RAISE EXCEPTION 'Media capture binding is immutable' USING ERRCODE='23514';
    END IF;
    IF OLD.capture_request_id IS NOT NULL AND NEW.media_type IS DISTINCT FROM OLD.media_type THEN
        RAISE EXCEPTION 'Capture media type is immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER tr_media_capture_binding BEFORE UPDATE OF capture_request_id,media_type ON media
    FOR EACH ROW EXECUTE FUNCTION guard_media_capture_binding();
