CREATE TABLE IF NOT EXISTS workflow_run_history (
  history_id bigserial PRIMARY KEY,
  workflow_run_id bigint NOT NULL REFERENCES workflow_run(run_id),
  task_run_id bigint NULL REFERENCES task_run(task_run_id),
  step_run_id bigint NULL REFERENCES step_run(step_run_id),
  house_id bigint NOT NULL REFERENCES house(house_id),
  event_type varchar(80) NOT NULL,
  from_status varchar(40),
  to_status varchar(40),
  payload text,
  occurred_at timestamp(6) without time zone NOT NULL
);
CREATE INDEX IF NOT EXISTS ix_workflow_history_run_time ON workflow_run_history(workflow_run_id, occurred_at DESC);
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
