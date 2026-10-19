-- Read-only inventory. Execute against the intended deployment DB only after choosing its schema.
SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank;
SELECT 'account' AS entity,count(*) AS rows FROM account
UNION ALL SELECT 'house',count(*) FROM house
UNION ALL SELECT 'house_member',count(*) FROM house_member
UNION ALL SELECT 'workflow',count(*) FROM workflow
UNION ALL SELECT 'mission',count(*) FROM mission;
-- Must return zero rows before authorization rollout.
SELECT h.house_id,h.owner_account_id
FROM house h
WHERE (SELECT count(*) FROM house_member m WHERE m.house_id=h.house_id AND m.role='OWNER' AND m.status='ACTIVE')<>1
 OR NOT EXISTS(SELECT 1 FROM house_member m WHERE m.house_id=h.house_id AND m.account_id=h.owner_account_id AND m.role='OWNER' AND m.status='ACTIVE');
-- Review unresolved legacy media/alert ownership; never invent a House mapping.
SELECT a.alert_id FROM alert a LEFT JOIN mission_event e ON e.mission_event_id=a.mission_event_id
LEFT JOIN mission m ON m.mission_id=e.mission_id LEFT JOIN robot r ON r.robot_id=m.robot_id
LEFT JOIN zone z ON z.zone_id=a.zone_id LEFT JOIN map mp ON mp.map_id=z.map_id
WHERE coalesce(r.house_id,mp.house_id) IS NULL;
