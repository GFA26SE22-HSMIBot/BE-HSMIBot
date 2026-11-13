-- Mission Route Plan snapshot (docs/workflow-mission/WORKFLOW_MISSION_ARCHITECTURE.md, "Mission Plan Snapshot and
-- Versioning"). Written once when a Mission starts: the ordered navigation targets resolved from Workflow steps,
-- Zones and Endpoints, and the Zone rules that applied. Later Map edits never change a started Mission's plan.
-- Additive: older Missions keep null and are shown from their step snapshots.
ALTER TABLE mission ADD COLUMN route_plan jsonb;
