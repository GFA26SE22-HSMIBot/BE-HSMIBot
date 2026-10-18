-- Phase 5A: immutable, house-scoped workflow definitions.
-- Existing workflow rows cannot be assigned to a House without an explicit business mapping.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM workflow) THEN
        RAISE EXCEPTION 'V9 requires explicit house mapping for legacy workflow rows before migration';
    END IF;
END $$;

ALTER TABLE workflow
    ADD COLUMN house_id bigint,
    ADD COLUMN workflow_key uuid,
    ADD COLUMN version_no integer,
    ADD COLUMN previous_workflow_id bigint,
    ADD COLUMN variable_contract jsonb NOT NULL DEFAULT '{}'::jsonb,
    ADD COLUMN created_by_account_id bigint,
    ADD COLUMN updated_by_account_id bigint;

ALTER TABLE workflow
    ALTER COLUMN house_id SET NOT NULL,
    ALTER COLUMN workflow_key SET NOT NULL,
    ALTER COLUMN version_no SET NOT NULL,
    ALTER COLUMN workflow_name SET NOT NULL,
    ALTER COLUMN status SET NOT NULL,
    ALTER COLUMN is_template SET NOT NULL,
    ADD CONSTRAINT fk_workflow_house FOREIGN KEY (house_id) REFERENCES house(house_id),
    ADD CONSTRAINT fk_workflow_previous FOREIGN KEY (previous_workflow_id) REFERENCES workflow(workflow_id),
    ADD CONSTRAINT fk_workflow_created_by FOREIGN KEY (created_by_account_id) REFERENCES account(account_id),
    ADD CONSTRAINT fk_workflow_updated_by FOREIGN KEY (updated_by_account_id) REFERENCES account(account_id),
    ADD CONSTRAINT uq_workflow_version UNIQUE (house_id, workflow_key, version_no),
    ADD CONSTRAINT ck_workflow_version CHECK (version_no > 0),
    ADD CONSTRAINT ck_workflow_name CHECK (length(btrim(workflow_name)) > 0),
    ADD CONSTRAINT ck_workflow_status CHECK (status IN ('DRAFT','ACTIVE','INACTIVE','ARCHIVED')),
    ADD CONSTRAINT ck_workflow_variables_object CHECK (jsonb_typeof(variable_contract) = 'object');

CREATE UNIQUE INDEX uq_workflow_active_version
    ON workflow(house_id, workflow_key) WHERE status = 'ACTIVE';
CREATE INDEX ix_workflow_house_status ON workflow(house_id, status);
CREATE INDEX ix_workflow_lineage ON workflow(house_id, workflow_key, version_no);

ALTER TABLE workflow_task
    ALTER COLUMN workflow_id SET NOT NULL,
    ALTER COLUMN task_name SET NOT NULL,
    ALTER COLUMN sequence_no SET NOT NULL,
    ALTER COLUMN is_required SET NOT NULL,
    ALTER COLUMN status SET NOT NULL,
    ADD CONSTRAINT uq_workflow_task_sequence UNIQUE (workflow_id, sequence_no),
    ADD CONSTRAINT ck_workflow_task_sequence CHECK (sequence_no >= 1),
    ADD CONSTRAINT ck_workflow_task_name CHECK (length(btrim(task_name)) > 0),
    ADD CONSTRAINT ck_workflow_task_status CHECK (status IN ('ENABLED','DISABLED'));

ALTER TABLE task_step
    ADD COLUMN action varchar(64),
    ADD COLUMN static_config jsonb NOT NULL DEFAULT '{}'::jsonb,
    ADD COLUMN input_contract jsonb NOT NULL DEFAULT '{}'::jsonb,
    ADD COLUMN output_mapping jsonb NOT NULL DEFAULT '{}'::jsonb;

ALTER TABLE task_step
    ALTER COLUMN workflow_task_id SET NOT NULL,
    ALTER COLUMN step_name SET NOT NULL,
    ALTER COLUMN step_type SET NOT NULL,
    ALTER COLUMN action SET NOT NULL,
    ALTER COLUMN sequence_no SET NOT NULL,
    ALTER COLUMN status SET NOT NULL,
    ADD CONSTRAINT uq_task_step_sequence UNIQUE (workflow_task_id, sequence_no),
    ADD CONSTRAINT ck_task_step_sequence CHECK (sequence_no >= 1),
    ADD CONSTRAINT ck_task_step_name CHECK (length(btrim(step_name)) > 0),
    ADD CONSTRAINT ck_task_step_status CHECK (status IN ('ENABLED','DISABLED')),
    ADD CONSTRAINT ck_task_step_timeout CHECK (timeout_seconds IS NULL OR timeout_seconds > 0),
    ADD CONSTRAINT ck_task_step_retry CHECK (retry_count IS NULL OR retry_count >= 0),
    ADD CONSTRAINT ck_task_step_retry_delay CHECK (retry_delay_seconds IS NULL OR retry_delay_seconds >= 0),
    ADD CONSTRAINT ck_task_step_static_object CHECK (jsonb_typeof(static_config) = 'object'),
    ADD CONSTRAINT ck_task_step_input_object CHECK (jsonb_typeof(input_contract) = 'object'),
    ADD CONSTRAINT ck_task_step_output_object CHECK (jsonb_typeof(output_mapping) = 'object');
