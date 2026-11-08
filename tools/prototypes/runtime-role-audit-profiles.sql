\set ON_ERROR_STOP on

-- Use exactly one selector with psql, for example -v adversarial=1 or -v candidate=1.
\if :{?adversarial}
GRANT hsmibot_runtime_adversarial TO hsmibot_runtime_login WITH INHERIT TRUE, SET FALSE;
GRANT USAGE ON SCHEMA public, p03_role_audit TO hsmibot_runtime_adversarial;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO hsmibot_runtime_adversarial;
GRANT USAGE, SELECT, UPDATE ON ALL SEQUENCES IN SCHEMA public TO hsmibot_runtime_adversarial;
GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA public TO hsmibot_runtime_adversarial;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA p03_role_audit TO hsmibot_runtime_adversarial;
GRANT USAGE, SELECT, UPDATE ON ALL SEQUENCES IN SCHEMA p03_role_audit TO hsmibot_runtime_adversarial;
GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA p03_role_audit TO hsmibot_runtime_adversarial;
\endif

\if :{?candidate}
REVOKE hsmibot_runtime_adversarial FROM hsmibot_runtime_login;
GRANT hsmibot_runtime_candidate TO hsmibot_runtime_login WITH INHERIT TRUE, SET FALSE;
GRANT USAGE ON SCHEMA public TO hsmibot_runtime_candidate;
REVOKE EXECUTE ON ALL FUNCTIONS IN SCHEMA public FROM PUBLIC;

GRANT SELECT, INSERT, UPDATE ON TABLE public.media TO hsmibot_runtime_candidate;
GRANT SELECT ON TABLE public.media_upload_intent TO hsmibot_runtime_candidate;
GRANT SELECT, INSERT, UPDATE ON TABLE public.media_storage_operation TO hsmibot_runtime_candidate;
GRANT SELECT, INSERT, UPDATE ON TABLE public.media_quota_reservation TO hsmibot_runtime_candidate;
GRANT SELECT, UPDATE ON TABLE public.media_quota_account TO hsmibot_runtime_candidate;
GRANT SELECT, INSERT, UPDATE ON TABLE public.mission TO hsmibot_runtime_candidate;
GRANT SELECT, INSERT, UPDATE ON TABLE public.mission_task TO hsmibot_runtime_candidate;
GRANT SELECT, INSERT, UPDATE ON TABLE public.mission_step TO hsmibot_runtime_candidate;
GRANT SELECT, INSERT ON TABLE public.mission_event TO hsmibot_runtime_candidate;
GRANT SELECT, INSERT, UPDATE ON TABLE public.robot TO hsmibot_runtime_candidate;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.map TO hsmibot_runtime_candidate;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.zone TO hsmibot_runtime_candidate;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.endpoint TO hsmibot_runtime_candidate;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.endpoint_group TO hsmibot_runtime_candidate;
GRANT SELECT, INSERT, DELETE ON TABLE public.endpoint_group_member TO hsmibot_runtime_candidate;
GRANT SELECT, INSERT, UPDATE ON TABLE public.house TO hsmibot_runtime_candidate;
GRANT SELECT, INSERT, UPDATE ON TABLE public.house_member TO hsmibot_runtime_candidate;
GRANT SELECT ON TABLE public.account TO hsmibot_runtime_candidate;
GRANT UPDATE (updated_at) ON TABLE public.account TO hsmibot_runtime_candidate;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.schedule TO hsmibot_runtime_candidate;
GRANT SELECT, INSERT, UPDATE ON TABLE public.schedule_execution TO hsmibot_runtime_candidate;
GRANT SELECT, INSERT, UPDATE ON TABLE public.gateway_command TO hsmibot_runtime_candidate;
GRANT SELECT, INSERT ON TABLE public.gateway_message TO hsmibot_runtime_candidate;
GRANT SELECT ON TABLE public.workflow, public.workflow_task TO hsmibot_runtime_candidate;
\endif
