-- Some databases were marked at V21 while the outbox DDL was not present
-- in the active schema. Re-assert the table/indexes idempotently.
CREATE TABLE IF NOT EXISTS workflow_event_outbox (
  outbox_id bigserial PRIMARY KEY,
  house_id bigint NOT NULL REFERENCES house(house_id),
  workflow_run_id bigint NOT NULL REFERENCES workflow_run(run_id),
  event_type varchar(80) NOT NULL,
  payload text NOT NULL,
  status varchar(20) NOT NULL,
  attempts integer NOT NULL DEFAULT 0,
  created_at timestamp(6) without time zone NOT NULL,
  published_at timestamp(6) without time zone
);
CREATE INDEX IF NOT EXISTS ix_workflow_outbox_pending ON workflow_event_outbox(status, outbox_id);
CREATE INDEX IF NOT EXISTS ix_workflow_outbox_house ON workflow_event_outbox(house_id, outbox_id);
