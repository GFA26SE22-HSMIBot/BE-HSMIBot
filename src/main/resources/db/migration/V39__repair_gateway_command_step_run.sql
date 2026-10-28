-- Repair legacy gateway_command tables created before step_run linkage existed.
ALTER TABLE gateway_command
    ADD COLUMN IF NOT EXISTS step_run_id bigint;

CREATE UNIQUE INDEX IF NOT EXISTS ux_gateway_command_step_run
    ON gateway_command(step_run_id)
    WHERE step_run_id IS NOT NULL;

DO $$
BEGIN
    IF to_regclass('public.step_run') IS NOT NULL AND NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conname = 'fk_gateway_command_step_run'
    ) THEN
        ALTER TABLE gateway_command
            ADD CONSTRAINT fk_gateway_command_step_run
            FOREIGN KEY (step_run_id) REFERENCES step_run(step_run_id);
    END IF;
END $$;
