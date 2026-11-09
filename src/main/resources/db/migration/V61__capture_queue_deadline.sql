-- No deadline is invented for existing V60 jobs, including offline/claimed jobs.
ALTER TABLE media_capture_request ADD COLUMN queue_expires_at timestamp;
ALTER TABLE media_capture_request ADD COLUMN cancellation_reason varchar(24);
ALTER TABLE media_capture_request ADD CONSTRAINT ck_capture_queue_deadline
    CHECK (queue_expires_at IS NULL OR queue_expires_at > created_at);
ALTER TABLE media_capture_request ADD CONSTRAINT ck_capture_cancellation_reason
    CHECK (cancellation_reason IS NULL OR
           (status='CANCELED' AND cancellation_reason IN ('USER_CANCELED','QUEUE_EXPIRED')));
CREATE INDEX ix_capture_queue_expiry ON media_capture_request(queue_expires_at,request_id)
    WHERE status='QUEUED' AND queue_expires_at IS NOT NULL;

CREATE FUNCTION guard_capture_queue_deadline() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP='UPDATE' THEN
        IF NEW.queue_expires_at IS DISTINCT FROM OLD.queue_expires_at THEN
            RAISE EXCEPTION 'Capture queue deadline is immutable' USING ERRCODE='23514';
        END IF;
        IF OLD.status='CANCELED' AND NEW.cancellation_reason IS DISTINCT FROM OLD.cancellation_reason THEN
            RAISE EXCEPTION 'Capture cancellation reason is immutable' USING ERRCODE='23514';
        END IF;
        IF OLD.status='QUEUED' AND NEW.status='CAPTURING'
                AND OLD.queue_expires_at <= clock_timestamp() AT TIME ZONE 'UTC' THEN
            RAISE EXCEPTION 'Capture queue deadline has passed' USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER tr_capture_queue_deadline BEFORE INSERT OR UPDATE ON media_capture_request
    FOR EACH ROW EXECUTE FUNCTION guard_capture_queue_deadline();
