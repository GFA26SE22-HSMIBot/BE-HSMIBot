-- Explicit isolated-staging fixture, not a Flyway migration. No runtime/result rows are written.
-- psql -v ON_ERROR_STOP=1 -v account_id=<OWNER> -v robot_id=<existing robot> -f scripts/mqtt-wait-definition.sql
\set ON_ERROR_STOP on
BEGIN;
CREATE TEMP TABLE mqtt_fixture_scope ON COMMIT DROP AS
SELECT r.robot_id,r.house_id,a.account_id
FROM robot r
JOIN house h ON h.house_id=r.house_id AND h.status='ACTIVE'
JOIN house_member hm ON hm.house_id=h.house_id AND hm.status='ACTIVE' AND hm.role='OWNER'
JOIN account a ON a.account_id=hm.account_id AND a.status='ACTIVE' AND a.email_verified_at IS NOT NULL AND a.system_role='USER'
WHERE r.robot_id=:'robot_id'::bigint AND a.account_id=:'account_id'::bigint;
DO $$ BEGIN
 IF (SELECT count(*) FROM mqtt_fixture_scope) <> 1 THEN
  RAISE EXCEPTION 'Fixture requires one existing robot and its eligible House OWNER';
 END IF;
END $$;
INSERT INTO workflow(house_id,workflow_key,version_no,variable_contract,created_by_account_id,updated_by_account_id,
 workflow_name,workflow_type,version,status,is_template,created_at,updated_at)
SELECT house_id,gen_random_uuid(),1,'{}'::jsonb,account_id,account_id,
 'MQTT one second acceptance','MQTT_WAIT','1','ACTIVE',false,current_timestamp,current_timestamp
FROM mqtt_fixture_scope
RETURNING workflow_id \gset mqtt_
INSERT INTO workflow_task(workflow_id,task_name,task_type,sequence_no,is_required,status,created_at,updated_at)
VALUES(:mqtt_workflow_id,'MQTT wait task','SEQUENCE',1,true,'ENABLED',current_timestamp,current_timestamp)
RETURNING workflow_task_id \gset mqtt_
INSERT INTO task_step(workflow_task_id,step_name,step_type,action,sequence_no,param_in,
 timeout_seconds,retry_count,retry_delay_seconds,status,static_config,input_contract,output_mapping,created_at,updated_at)
VALUES(:mqtt_workflow_task_id,'Wait one second','CONDITION','WAIT',1,'{"duration_seconds":1}',
 120,0,0,'ENABLED','{"schemaVersion":1,"durationSeconds":1}'::jsonb,'{}'::jsonb,'{}'::jsonb,current_timestamp,current_timestamp);
COMMIT;
\echo Created isolated MQTT definition workflow_id=:mqtt_workflow_id
