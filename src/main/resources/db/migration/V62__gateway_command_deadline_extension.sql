-- V45 froze gateway_command.expires_at, but a STEP_RESULT for a MOVE_TO_POINT that ran longer than the
-- later steps' COMMAND_ACK delivery windows extends those windows (MissionExecutionService.keepLaterDeadlines).
-- On PostgreSQL that update raised, the result transaction rolled back, no RESULT_ACK was sent and the Mission
-- stayed RUNNING. Allow only a forward move of an unacknowledged command's deadline. Identity, payload (the
-- frozen wire body, including its published expiresAt) and acknowledged outcomes stay immutable.
CREATE OR REPLACE FUNCTION protect_gateway_command_v40() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF NEW.command_id IS DISTINCT FROM OLD.command_id OR NEW.robot_id IS DISTINCT FROM OLD.robot_id
 OR NEW.mission_step_id IS DISTINCT FROM OLD.mission_step_id OR NEW.command_key IS DISTINCT FROM OLD.command_key
 OR NEW.transport IS DISTINCT FROM OLD.transport OR NEW.action IS DISTINCT FROM OLD.action
 OR NEW.payload IS DISTINCT FROM OLD.payload OR NEW.expires_at IS NULL OR NEW.expires_at < OLD.expires_at
 OR (OLD.status='ACKED' AND NEW.expires_at IS DISTINCT FROM OLD.expires_at)
 THEN RAISE EXCEPTION 'Command identity, request and deadline are immutable'; END IF;
 IF OLD.status='ACKED' AND (NEW.status IS DISTINCT FROM OLD.status OR NEW.acked_at IS DISTINCT FROM OLD.acked_at)
 THEN RAISE EXCEPTION 'Acknowledged command outcome is immutable'; END IF;
 RETURN NEW;
END $$;
