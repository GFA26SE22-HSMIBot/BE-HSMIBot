-- Deterministic, non-production sample data for local/demo verification.
-- This migration never creates or changes an ADMIN account.  All sample accounts
-- are USER accounts with fictitious, already-verified identities.  The password
-- hash is a standard demo hash for the documented local-only password.
DO $$
DECLARE
    owner_id bigint;
    member_id bigint;
    second_owner_id bigint;
    house_id_value bigint;
    second_house_id bigint;
    owner_member_id bigint;
    member_member_id bigint;
    second_owner_member_id bigint;
    map_id_value bigint;
    second_map_id bigint;
    zone_id_value bigint;
    second_zone_id bigint;
    robot_id_value bigint;
    second_robot_id bigint;
    workflow_id_value bigint;
    workflow_task_id_value bigint;
    task_step_id_value bigint;
    flow_index integer;
    task_id bigint;
    step_id bigint;
    mission_id_value bigint;
    event_id_value bigint;
    alert_id_value bigint;
    recipient_id_value bigint;
    schedule_id_value bigint;
    sample_t0 timestamp := timestamp '2026-01-15 08:00:00';
    demo_hash text := '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy';
    flow_names text[] := ARRAY[
      'Routine Patrol','Entrance Inspection','Home Security Check','Battery Return',
      'Temperature Monitoring','Night Patrol','Charging Station Return',
      'Restricted Area Inspection','Manual Inspection'];
    flow_descriptions text[] := ARRAY[
      'Tuần tra Zone mẫu theo tuyến định sẵn.','Đi tới điểm kiểm tra cửa ra vào.',
      'Kiểm tra khu vực sinh hoạt theo tuyến tuần tra.','Đi về điểm sạc được cấu hình.',
      'Đi tới khu vực cần kiểm tra nhiệt độ.','Tuần tra ban đêm theo Zone mẫu.',
      'Đưa Robot về Charging Station.','Kiểm tra khu vực giới hạn theo chính sách Map.',
      'Đi tới điểm kiểm tra theo yêu cầu người dùng.'];
    flow_actions text[] := ARRAY[
      'PATROL_ZONE','MOVE_TO_POINT','PATROL_ZONE','DOCK','MOVE_TO_POINT',
      'PATROL_ZONE','DOCK','PATROL_ZONE','MOVE_TO_POINT'];
    flow_step_types text[] := ARRAY[
      'NAVIGATE','NAVIGATE','NAVIGATE','NAVIGATE','NAVIGATE',
      'NAVIGATE','NAVIGATE','NAVIGATE','NAVIGATE'];
BEGIN
    -- Stable identities are validated before any insert. Conflicts fail closed.
    IF EXISTS (
        SELECT email FROM account
        WHERE email IN ('demo.owner@example.test','demo.member@example.test','demo.second-owner@example.test')
        GROUP BY email HAVING count(*) > 1
    ) THEN
        RAISE EXCEPTION 'V47 stopped: duplicate demo account email exists';
    END IF;
    IF EXISTS (
        SELECT 1 FROM account
        WHERE email IN ('demo.owner@example.test','demo.member@example.test','demo.second-owner@example.test')
          AND system_role IS DISTINCT FROM 'USER'
    ) THEN
        RAISE EXCEPTION 'V47 stopped: a demo email belongs to a non-USER account';
    END IF;
    IF EXISTS (
        SELECT 1 FROM house
        WHERE house_name='Demo Smart House'
          AND description IS DISTINCT FROM 'Dữ liệu mẫu House A cho kiểm thử nhiều thành viên và robot. [seed:hsmibot-v47:house-a]'
    ) OR EXISTS (
        SELECT 1 FROM house
        WHERE house_name='Demo Second House'
          AND description IS DISTINCT FROM 'House B để kiểm thử cách ly authorization. [seed:hsmibot-v47:house-b]'
    ) THEN
        RAISE EXCEPTION 'V47 stopped: a demo House name is already used by a different record';
    END IF;
    IF EXISTS (
        SELECT description FROM house
        WHERE description IN (
          'Dữ liệu mẫu House A cho kiểm thử nhiều thành viên và robot. [seed:hsmibot-v47:house-a]',
          'House B để kiểm thử cách ly authorization. [seed:hsmibot-v47:house-b]'
        )
        GROUP BY description HAVING count(*) > 1
    ) THEN
        RAISE EXCEPTION 'V47 stopped: duplicate stable demo House marker exists';
    END IF;
    IF EXISTS (
        SELECT 1 FROM house
        WHERE description='Dữ liệu mẫu House A cho kiểm thử nhiều thành viên và robot. [seed:hsmibot-v47:house-a]'
          AND owner_account_id IS DISTINCT FROM (SELECT account_id FROM account WHERE email='demo.owner@example.test')
    ) OR EXISTS (
        SELECT 1 FROM house
        WHERE description='House B để kiểm thử cách ly authorization. [seed:hsmibot-v47:house-b]'
          AND owner_account_id IS DISTINCT FROM (SELECT account_id FROM account WHERE email='demo.second-owner@example.test')
    ) THEN
        RAISE EXCEPTION 'V47 stopped: a stable demo House marker belongs to another owner';
    END IF;
    IF EXISTS (
        SELECT 1 FROM map
        WHERE bundle_key='00000000-0000-0000-0000-000000000101'
          AND house_id IS DISTINCT FROM (
              SELECT h.house_id FROM house h
              JOIN account a ON a.account_id=h.owner_account_id
              WHERE a.email='demo.owner@example.test'
                AND h.house_name='Demo Smart House'
                AND h.description='Dữ liệu mẫu House A cho kiểm thử nhiều thành viên và robot. [seed:hsmibot-v47:house-a]'
          )
    ) THEN
        RAISE EXCEPTION 'V47 stopped: demo Map A bundle key belongs to another House';
    END IF;
    IF EXISTS (
        SELECT 1 FROM map
        WHERE bundle_key='00000000-0000-0000-0000-000000000102'
          AND house_id IS DISTINCT FROM (
              SELECT h.house_id FROM house h
              JOIN account a ON a.account_id=h.owner_account_id
              WHERE a.email='demo.second-owner@example.test'
                AND h.house_name='Demo Second House'
                AND h.description='House B để kiểm thử cách ly authorization. [seed:hsmibot-v47:house-b]'
          )
    ) THEN
        RAISE EXCEPTION 'V47 stopped: demo Map B bundle key belongs to another House';
    END IF;

    -- Accounts: USER only; never use or modify the pre-existing system ADMIN.
    INSERT INTO account(email,password_hash,full_name,phone,status,email_verified_at,system_role,created_at,updated_at)
    SELECT 'demo.owner@example.test',demo_hash,'Demo House Owner','0900000001','ACTIVE',sample_t0,'USER',sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM account WHERE email='demo.owner@example.test');
    INSERT INTO account(email,password_hash,full_name,phone,status,email_verified_at,system_role,created_at,updated_at)
    SELECT 'demo.member@example.test',demo_hash,'Demo House Member','0900000002','ACTIVE',sample_t0,'USER',sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM account WHERE email='demo.member@example.test');
    INSERT INTO account(email,password_hash,full_name,phone,status,email_verified_at,system_role,created_at,updated_at)
    SELECT 'demo.second-owner@example.test',demo_hash,'Second House Owner','0900000003','ACTIVE',sample_t0,'USER',sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM account WHERE email='demo.second-owner@example.test');

    SELECT account_id INTO STRICT owner_id FROM account WHERE email='demo.owner@example.test';
    SELECT account_id INTO STRICT member_id FROM account WHERE email='demo.member@example.test';
    SELECT account_id INTO STRICT second_owner_id FROM account WHERE email='demo.second-owner@example.test';

    INSERT INTO house(owner_account_id,house_name,address,description,status,created_at,updated_at)
    SELECT owner_id,'Demo Smart House','123 Demo Street','Dữ liệu mẫu House A cho kiểm thử nhiều thành viên và robot. [seed:hsmibot-v47:house-a]','ACTIVE',sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM house WHERE owner_account_id=owner_id AND house_name='Demo Smart House' AND description='Dữ liệu mẫu House A cho kiểm thử nhiều thành viên và robot. [seed:hsmibot-v47:house-a]');
    SELECT house_id INTO STRICT house_id_value FROM house WHERE owner_account_id=owner_id AND house_name='Demo Smart House' AND description='Dữ liệu mẫu House A cho kiểm thử nhiều thành viên và robot. [seed:hsmibot-v47:house-a]';

    INSERT INTO house_member(house_id,account_id,role,nickname,display_name,status,joined_at,created_at,updated_at)
    SELECT house_id_value,owner_id,'OWNER','Owner','Demo House Owner','ACTIVE',sample_t0,sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM house_member WHERE house_id=house_id_value AND account_id=owner_id);
    INSERT INTO house_member(house_id,account_id,role,nickname,display_name,status,joined_at,created_at,updated_at)
    SELECT house_id_value,member_id,'MEMBER','Member','Demo House Member','ACTIVE',sample_t0,sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM house_member WHERE house_id=house_id_value AND account_id=member_id);
    INSERT INTO house_member(house_id,account_id,role,nickname,display_name,status,joined_at,created_at,updated_at)
    SELECT house_id_value,NULL,'MEMBER','Guest','Demo Guest Member','ACTIVE',sample_t0,sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM house_member WHERE house_id=house_id_value AND nickname='Guest');

    INSERT INTO house(owner_account_id,house_name,address,description,status,created_at,updated_at)
    SELECT second_owner_id,'Demo Second House','456 Demo Avenue','House B để kiểm thử cách ly authorization. [seed:hsmibot-v47:house-b]','ACTIVE',sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM house WHERE owner_account_id=second_owner_id AND house_name='Demo Second House' AND description='House B để kiểm thử cách ly authorization. [seed:hsmibot-v47:house-b]');
    SELECT house_id INTO STRICT second_house_id FROM house WHERE owner_account_id=second_owner_id AND house_name='Demo Second House' AND description='House B để kiểm thử cách ly authorization. [seed:hsmibot-v47:house-b]';
    INSERT INTO house_member(house_id,account_id,role,nickname,display_name,status,joined_at,created_at,updated_at)
    SELECT second_house_id,second_owner_id,'OWNER','Owner','Second House Owner','ACTIVE',sample_t0,sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM house_member WHERE house_id=second_house_id AND account_id=second_owner_id);
    INSERT INTO house_member(house_id,account_id,role,nickname,display_name,status,joined_at,created_at,updated_at)
    SELECT second_house_id,member_id,'MEMBER','Member','Demo House Member','ACTIVE',sample_t0,sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM house_member WHERE house_id=second_house_id AND account_id=member_id);

    SELECT house_member_id INTO STRICT owner_member_id FROM house_member WHERE house_id=house_id_value AND account_id=owner_id;
    SELECT house_member_id INTO STRICT member_member_id FROM house_member WHERE house_id=house_id_value AND account_id=member_id;
    SELECT house_member_id INTO STRICT second_owner_member_id FROM house_member WHERE house_id=second_house_id AND account_id=second_owner_id;
    INSERT INTO face_profile(house_member_id,profile_name,status,requires_owner_activation,created_at,updated_at)
    SELECT owner_member_id,'Demo Owner Face','PENDING',false,sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM face_profile WHERE house_member_id=owner_member_id);

    INSERT INTO house_access_policy(house_id,member_live_view_enabled,member_history_enabled,member_media_enabled,revision)
    VALUES (house_id_value,true,true,true,0),(second_house_id,false,false,false,0)
    ON CONFLICT (house_id) DO NOTHING;
    INSERT INTO away_mode(house_id,timezone,enabled,movement_detection_enabled,intrusion_detection_enabled,fire_detection_enabled,notification_enabled,mode_name,trigger_type,timeout_seconds,created_at,updated_at)
    VALUES (house_id_value,'Asia/Ho_Chi_Minh',true,true,true,true,true,'Away mode demo','MANUAL',30,sample_t0,sample_t0),
           (second_house_id,'Asia/Ho_Chi_Minh',false,false,false,false,true,'Away mode demo','MANUAL',30,sample_t0,sample_t0)
    ON CONFLICT (house_id) DO NOTHING;
    INSERT INTO sensor_threshold(house_id,metric,sensor_type,unit,warning_value,critical_value,min_value,max_value,severity,enabled,created_at,updated_at)
    VALUES (house_id_value,'temperature','TEMPERATURE','C',45,60,-10,80,'HIGH',true,sample_t0,sample_t0),
           (house_id_value,'smoke','SMOKE','ppm',80,150,0,1000,'CRITICAL',true,sample_t0,sample_t0),
           (second_house_id,'temperature','TEMPERATURE','C',45,60,-10,80,'HIGH',true,sample_t0,sample_t0)
    ON CONFLICT (house_id,metric) DO NOTHING;

    -- Map metadata is seeded without private files; file upload can replace the
    -- demo bundle through the normal Mapping import flow.
    INSERT INTO map(house_id,map_name,map_version,map_type,status,resolution,origin_x,origin_y,origin_yaw,width,height,floor_number,room_number,robot_map_key,frame_id,bundle_key,created_at,updated_at)
    SELECT house_id_value,'Demo Ground Floor','demo-v1','OCCUPANCY','INACTIVE',0.05,0,0,0,800,600,1,1,'demo-ground-floor','map','00000000-0000-0000-0000-000000000101',sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM map WHERE bundle_key='00000000-0000-0000-0000-000000000101');
    SELECT map_id INTO STRICT map_id_value FROM map WHERE bundle_key='00000000-0000-0000-0000-000000000101';
    INSERT INTO map(house_id,map_name,map_version,map_type,status,resolution,origin_x,origin_y,origin_yaw,width,height,floor_number,room_number,robot_map_key,frame_id,bundle_key,created_at,updated_at)
    SELECT second_house_id,'Second House Map','demo-v1','OCCUPANCY','INACTIVE',0.05,0,0,0,640,480,1,1,'demo-second-house','map','00000000-0000-0000-0000-000000000102',sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM map WHERE bundle_key='00000000-0000-0000-0000-000000000102');
    SELECT map_id INTO STRICT second_map_id FROM map WHERE bundle_key='00000000-0000-0000-0000-000000000102';

    INSERT INTO zone(map_id,zone_key,zone_name,zone_type,frame_id,boundary_data,status,allowed_robot,restricted,priority,created_at,updated_at)
    SELECT map_id_value,'LIVING_ROOM','Living Room','NO_STOP','map','[{"x":0,"y":0},{"x":4,"y":0},{"x":4,"y":3},{"x":0,"y":3}]','INACTIVE',true,false,1, sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM zone WHERE map_id=map_id_value AND zone_key='LIVING_ROOM');
    INSERT INTO zone(map_id,zone_key,zone_name,zone_type,frame_id,boundary_data,status,allowed_robot,restricted,priority,speed_limit,created_at,updated_at)
    SELECT map_id_value,'STAIR_SPEED','Stair Speed Limit','SPEED','map','[{"x":5,"y":0},{"x":8,"y":0},{"x":8,"y":3},{"x":5,"y":3}]','INACTIVE',true,false,2,0.4,sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM zone WHERE map_id=map_id_value AND zone_key='STAIR_SPEED');
    INSERT INTO zone(map_id,zone_key,zone_name,zone_type,frame_id,boundary_data,status,allowed_robot,restricted,priority,created_at,updated_at)
    SELECT map_id_value,'RESTRICTED_STORAGE','Restricted Storage','KEEP_OUT','map','[{"x":0,"y":5},{"x":3,"y":5},{"x":3,"y":8},{"x":0,"y":8}]','INACTIVE',false,true,10,sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM zone WHERE map_id=map_id_value AND zone_key='RESTRICTED_STORAGE');
    INSERT INTO zone(map_id,zone_key,zone_name,zone_type,frame_id,boundary_data,status,allowed_robot,restricted,priority,created_at,updated_at)
    SELECT second_map_id,'ENTRY_NO_STOP','Entry No Stop','NO_STOP','map','[{"x":0,"y":0},{"x":3,"y":0},{"x":3,"y":2},{"x":0,"y":2}]','INACTIVE',true,false,1,sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM zone WHERE map_id=second_map_id AND zone_key='ENTRY_NO_STOP');
    SELECT zone_id INTO STRICT zone_id_value FROM zone WHERE map_id=map_id_value AND zone_key='LIVING_ROOM';
    SELECT zone_id INTO STRICT second_zone_id FROM zone WHERE map_id=second_map_id AND zone_key='ENTRY_NO_STOP';

    INSERT INTO endpoint(map_id,endpoint_key,endpoint_name,endpoint_type,frame_id,position_x,position_y,orientation,status,created_at,updated_at)
    VALUES (map_id_value,'HOME_CHARGER','Home Charger','CHARGER','map',0,0,0,'INACTIVE',sample_t0,sample_t0),
           (map_id_value,'LIVING_WAYPOINT','Living Room Waypoint','WAYPOINT','map',2,1,1.57,'INACTIVE',sample_t0,sample_t0),
           (second_map_id,'SECOND_PARK','Second House Park','PARK','map',1,1,0,'INACTIVE',sample_t0,sample_t0)
    ON CONFLICT (map_id,endpoint_key) DO NOTHING;
    INSERT INTO endpoint_group(map_id,group_name,description,group_type,status,created_at,updated_at)
    SELECT map_id_value,'Demo Patrol Route','Tuyến tuần tra mẫu','PATROL','INACTIVE',sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM endpoint_group WHERE map_id=map_id_value AND group_name='Demo Patrol Route');
    INSERT INTO endpoint_group_member(endpoint_group_id,endpoint_id,map_id,sequence_no,required)
    SELECT g.endpoint_group_id,e.endpoint_id,map_id_value,0,true
    FROM endpoint_group g JOIN endpoint e ON e.map_id=map_id_value AND e.endpoint_key='HOME_CHARGER'
    WHERE g.map_id=map_id_value AND g.group_name='Demo Patrol Route'
      AND NOT EXISTS (SELECT 1 FROM endpoint_group_member x WHERE x.endpoint_group_id=g.endpoint_group_id AND x.endpoint_id=e.endpoint_id);

    INSERT INTO robot(house_id,robot_name,serial_number,model,firmware_version,hardware_version,ip_address,mac_address,status,battery_level,battery_voltage,current_map_id,current_zone_id,last_position_x,last_position_y,last_orientation,last_seen_at,created_at,updated_at)
    SELECT house_id_value,'HSMIBot Demo Patrol','HSMI-DEMO-001','HSMIBot-MK1','2.0.0-demo','1.0-demo','192.0.2.21','02:00:00:00:01:01','ONLINE',87.50,12.60,NULL,NULL,2.00,1.00,1.57,sample_t0+interval '10 minutes',sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM robot WHERE serial_number='HSMI-DEMO-001');
    SELECT robot_id INTO STRICT robot_id_value FROM robot WHERE serial_number='HSMI-DEMO-001';
    INSERT INTO robot(house_id,robot_name,serial_number,model,firmware_version,hardware_version,status,battery_level,battery_voltage,current_map_id,current_zone_id,last_position_x,last_position_y,last_orientation,created_at,updated_at)
    SELECT second_house_id,'HSMIBot Second Demo','HSMI-DEMO-002','HSMIBot-MK1','2.0.0-demo','1.0-demo','OFFLINE',100,12.60,NULL,NULL,1,1,0,sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM robot WHERE serial_number='HSMI-DEMO-002');
    SELECT robot_id INTO STRICT second_robot_id FROM robot WHERE serial_number='HSMI-DEMO-002';

    INSERT INTO telemetry(robot_id,recorded_at,battery_level,battery_voltage,position_x,position_y,orientation,linear_velocity,angular_velocity,temperature,network_status,robot_status)
    SELECT robot_id_value,sample_t0,91,12.70,1.2,0.8,1.20,0.20,0.01,31.5,'CONNECTED','ONLINE'
    WHERE NOT EXISTS (SELECT 1 FROM telemetry WHERE robot_id=robot_id_value AND recorded_at=sample_t0);
    INSERT INTO telemetry(robot_id,recorded_at,battery_level,battery_voltage,position_x,position_y,orientation,linear_velocity,angular_velocity,temperature,network_status,robot_status)
    SELECT robot_id_value,sample_t0+interval '5 minutes',89,12.65,1.7,0.9,1.40,0.15,0.02,32.1,'CONNECTED','ONLINE'
    WHERE NOT EXISTS (SELECT 1 FROM telemetry WHERE robot_id=robot_id_value AND recorded_at=sample_t0+interval '5 minutes');
    INSERT INTO telemetry(robot_id,recorded_at,battery_level,battery_voltage,position_x,position_y,orientation,linear_velocity,angular_velocity,temperature,network_status,robot_status)
    SELECT robot_id_value,sample_t0+interval '10 minutes',87.5,12.60,2.0,1.0,1.57,0,0,32.4,'CONNECTED','ONLINE'
    WHERE NOT EXISTS (SELECT 1 FROM telemetry WHERE robot_id=robot_id_value AND recorded_at=sample_t0+interval '10 minutes');

    -- Nine house-scoped workflow definitions. Every definition has a concrete
    -- supported NAVIGATE action; no unimplemented sensing/notification action is
    -- presented as runnable seed data. The Map bundle is metadata-only, so these
    -- definitions remain DRAFT until a real bundle is provisioned.
    FOR flow_index IN 1..9 LOOP
      INSERT INTO workflow(house_id,workflow_key,version_no,workflow_name,workflow_type,description,status,is_template,variable_contract,created_by_account_id,updated_by_account_id,created_at,updated_at)
      SELECT house_id_value,('00000000-0000-0000-0000-0000000002'||lpad(flow_index::text,2,'0'))::uuid,1,
        flow_names[flow_index],'CORE_DEMO',flow_descriptions[flow_index],'DRAFT',false,'{}'::jsonb,owner_id,owner_id,sample_t0,sample_t0
      WHERE NOT EXISTS (SELECT 1 FROM workflow WHERE house_id=house_id_value AND workflow_key=('00000000-0000-0000-0000-0000000002'||lpad(flow_index::text,2,'0'))::uuid AND version_no=1);
      SELECT workflow_id INTO STRICT workflow_id_value FROM workflow WHERE house_id=house_id_value AND workflow_key=('00000000-0000-0000-0000-0000000002'||lpad(flow_index::text,2,'0'))::uuid AND version_no=1;
      INSERT INTO workflow_task(workflow_id,task_name,task_type,description,sequence_no,is_required,status,created_at,updated_at)
      SELECT workflow_id_value,flow_names[flow_index]||' Task','ROBOT_NAVIGATION',flow_descriptions[flow_index],1,true,'ENABLED',sample_t0,sample_t0
      WHERE NOT EXISTS (SELECT 1 FROM workflow_task WHERE workflow_id=workflow_id_value AND sequence_no=1);
      SELECT workflow_task_id INTO STRICT workflow_task_id_value FROM workflow_task WHERE workflow_id=workflow_id_value AND sequence_no=1;
      INSERT INTO task_step(workflow_task_id,step_name,step_type,action,description,sequence_no,status,timeout_seconds,retry_count,retry_delay_seconds,static_config,input_contract,output_mapping,created_at,updated_at)
      SELECT workflow_task_id_value,flow_names[flow_index]||' Step',flow_step_types[flow_index],flow_actions[flow_index],flow_descriptions[flow_index],1,'ENABLED',120,1,5,
        CASE flow_actions[flow_index]
          WHEN 'PATROL_ZONE' THEN jsonb_build_object('schemaVersion',1,'zoneKey','LIVING_ROOM','pathPattern','ZIGZAG','coverageRequired',100,'maxSpeed',0.2)
          WHEN 'MOVE_TO_POINT' THEN jsonb_build_object('schemaVersion',1,'endpointKey','LIVING_WAYPOINT','maxSpeed',0.2)
          WHEN 'DOCK' THEN jsonb_build_object('schemaVersion',1,'dockEndpointKey','HOME_CHARGER','maxSpeed',0.2)
        END,'{}'::jsonb,'{}'::jsonb,sample_t0,sample_t0
      WHERE NOT EXISTS (SELECT 1 FROM task_step WHERE workflow_task_id=workflow_task_id_value AND sequence_no=1);
    END LOOP;
    SELECT workflow_id INTO STRICT workflow_id_value FROM workflow WHERE house_id=house_id_value AND workflow_key='00000000-0000-0000-0000-000000000201'::uuid AND version_no=1;
    SELECT workflow_task_id INTO STRICT workflow_task_id_value FROM workflow_task WHERE workflow_id=workflow_id_value AND sequence_no=1;
    SELECT task_step_id INTO STRICT task_step_id_value FROM task_step WHERE workflow_task_id=workflow_task_id_value AND sequence_no=1;

    INSERT INTO schedule(house_id,workflow_id,created_by_account_id,schedule_name,description,schedule_type,cron_expression,enabled,status,robot_selection,robot_id,timezone,misfire_policy,max_retries,retry_count,start_at,last_run_at,created_at,updated_at)
    SELECT house_id_value,workflow_id_value,owner_id,'Demo Patrol Schedule','Lịch mẫu đang tạm dừng; chỉ kích hoạt sau khi Map bundle thật được provision.','CRON','0 0/30 * * * *',false,'PAUSED','FIXED',robot_id_value,'Asia/Ho_Chi_Minh','SKIP',2,0,sample_t0,sample_t0+interval '15 minutes',sample_t0,sample_t0
    WHERE NOT EXISTS (SELECT 1 FROM schedule WHERE schedule_name='Demo Patrol Schedule');
    SELECT schedule_id INTO STRICT schedule_id_value FROM schedule WHERE house_id=house_id_value AND workflow_id=workflow_id_value AND schedule_name='Demo Patrol Schedule';

    INSERT INTO mission(robot_id,requested_by,workflow_id,schedule_id,mission_name,mission_type,priority,status,trigger_type,execution_snapshot,request_key,request_fingerprint,context_json,created_at,started_at,completed_at,start_position_x,start_position_y,error_message)
    SELECT robot_id_value,owner_id,workflow_id_value,schedule_id_value,'Demo Patrol - Map Pending','SECURITY_FIRE_PATROL',5,'FAILED','MANUAL',
      jsonb_build_object('workflowId',workflow_id_value,'versionNo',1,'robotId',robot_id_value,'sample',true),'demo-mission-001','demo-fingerprint-001','{}',sample_t0,sample_t0+interval '5 minutes',sample_t0+interval '15 minutes',0,0,'MAP_BUNDLE_NOT_PROVISIONED'
    WHERE NOT EXISTS (SELECT 1 FROM mission WHERE request_key='demo-mission-001');
    SELECT mission_id INTO STRICT mission_id_value FROM mission WHERE request_key='demo-mission-001';
    INSERT INTO mission_task(mission_id,workflow_task_id,task_name,task_type,sequence_no,status,started_at,completed_at,input_data,output_data)
    SELECT mission_id_value,workflow_task_id_value,flow_names[1]||' Task','ROBOT_NAVIGATION',1,'FAILED',sample_t0+interval '5 minutes',sample_t0+interval '15 minutes','{}','{"error":"MAP_BUNDLE_NOT_PROVISIONED"}'
    WHERE NOT EXISTS (SELECT 1 FROM mission_task WHERE mission_id=mission_id_value AND sequence_no=1);
    SELECT mission_task_id INTO STRICT task_id FROM mission_task WHERE mission_id=mission_id_value AND sequence_no=1;
    INSERT INTO mission_step(mission_task_id,task_step_id,sequence_no,step_type,action,status,retry_count,started_at,completed_at,input_data,output_data)
    SELECT task_id,task_step_id_value,1,flow_step_types[1],flow_actions[1],'FAILED',1,sample_t0+interval '5 minutes',sample_t0+interval '15 minutes','{}','{"error":"MAP_BUNDLE_NOT_PROVISIONED"}'
    WHERE NOT EXISTS (SELECT 1 FROM mission_step WHERE mission_task_id=task_id AND sequence_no=1);
    SELECT mission_step_id INTO STRICT step_id FROM mission_step WHERE mission_task_id=task_id AND sequence_no=1;

    -- The former workflow-run and mission-history tables are archived by V45 in
    -- the mission-only architecture. MissionTask/MissionStep and MissionEvent
    -- below are the public runtime history for this sample.
    INSERT INTO mission_event(mission_id,mission_step_id,robot_id,event_type,severity,source,title,description,sensor_type,sensor_value,sensor_unit,detected_position_x,detected_position_y,detected_zone_id,confidence_score,event_data,occurred_at,idempotency_key)
    SELECT mission_id_value,step_id,robot_id_value,'PATROL_CHECK','INFO','ROBOT','Environment normal','Sample normal temperature reading before the smoke threshold breach.','TEMPERATURE',32.4,'C',2,1,zone_id_value,0.99,'{"sample":true,"threshold":"normal"}',sample_t0+interval '10 minutes','demo-event-normal-001'
    WHERE NOT EXISTS (SELECT 1 FROM mission_event WHERE idempotency_key='demo-event-normal-001');
    INSERT INTO mission_event(mission_id,mission_step_id,robot_id,event_type,severity,source,title,description,sensor_type,sensor_value,sensor_unit,detected_position_x,detected_position_y,detected_zone_id,confidence_score,event_data,occurred_at,idempotency_key)
    SELECT mission_id_value,step_id,robot_id_value,'SMOKE_DETECTED','CRITICAL','ROBOT','Smoke detected in Living Room','Sample smoke threshold breach; not a real safety signal.','SMOKE',180,'ppm',2,1,zone_id_value,0.99,'{"sample":true,"threshold":"critical"}',sample_t0+interval '12 minutes','demo-event-001'
    WHERE NOT EXISTS (SELECT 1 FROM mission_event WHERE idempotency_key='demo-event-001');
    SELECT mission_event_id INTO STRICT event_id_value FROM mission_event WHERE idempotency_key='demo-event-001';

    INSERT INTO alert(house_id,mission_event_id,zone_id,dedupe_key,cooldown_key,cooldown_until,alert_type,severity,source,title,message,status,created_at)
    SELECT house_id_value,event_id_value,zone_id_value,'demo-alert-smoke-001','SMOKE:ZONE:LIVING_ROOM',sample_t0+interval '17 minutes','SMOKE','CRITICAL','ROBOT','Demo smoke alert','Dữ liệu mẫu cảnh báo khói; không phải cảnh báo thật.','OPEN',sample_t0+interval '12 minutes'
    WHERE NOT EXISTS (SELECT 1 FROM alert WHERE dedupe_key='demo-alert-smoke-001');
    SELECT alert_id INTO STRICT alert_id_value FROM alert WHERE dedupe_key='demo-alert-smoke-001';
    INSERT INTO alert_recipient(alert_id,house_member_id,delivery_channel,delivery_order,delivery_status,sent_at,delivered_at,read_at,snapshot_house_id,snapshot_house_name,snapshot_map_id,snapshot_map_name,snapshot_map_version,snapshot_map_resolution,snapshot_map_origin_x,snapshot_map_origin_y,snapshot_map_origin_yaw,snapshot_frame_id,snapshot_zone_id,snapshot_zone_key,snapshot_zone_name,snapshot_zone_boundary)
    SELECT alert_id_value,owner_member_id,'IN_APP',1,'DELIVERED',sample_t0+interval '13 minutes',sample_t0+interval '13 minutes',sample_t0+interval '20 minutes',house_id_value,'Demo Smart House',map_id_value,'Demo Ground Floor','demo-v1',0.05,0,0,0,'map',zone_id_value,'LIVING_ROOM','Living Room','[{"x":0,"y":0},{"x":4,"y":0},{"x":4,"y":3},{"x":0,"y":3}]'
    WHERE NOT EXISTS (SELECT 1 FROM alert_recipient WHERE alert_id=alert_id_value AND house_member_id=owner_member_id);
    SELECT alert_recipient_id INTO STRICT recipient_id_value FROM alert_recipient WHERE alert_id=alert_id_value AND house_member_id=owner_member_id;
    INSERT INTO alert_recipient(alert_id,house_member_id,delivery_channel,delivery_order,delivery_status,sent_at,delivered_at,read_at,snapshot_house_id,snapshot_house_name,snapshot_map_id,snapshot_map_name,snapshot_map_version,snapshot_map_resolution,snapshot_map_origin_x,snapshot_map_origin_y,snapshot_map_origin_yaw,snapshot_frame_id,snapshot_zone_id,snapshot_zone_key,snapshot_zone_name,snapshot_zone_boundary)
    SELECT alert_id_value,member_member_id,'IN_APP',2,'PENDING',NULL,NULL,NULL,house_id_value,'Demo Smart House',map_id_value,'Demo Ground Floor','demo-v1',0.05,0,0,0,'map',zone_id_value,'LIVING_ROOM','Living Room','[{"x":0,"y":0},{"x":4,"y":0},{"x":4,"y":3},{"x":0,"y":3}]'
    WHERE NOT EXISTS (SELECT 1 FROM alert_recipient WHERE alert_id=alert_id_value AND house_member_id=member_member_id);
    INSERT INTO media(mission_event_id,alert_id,file_name,file_path,object_key,storage_url,file_size,media_type,mime_type,upload_status,upload_attempt,captured_at,created_at)
    SELECT event_id_value,alert_id_value,'demo-smoke-evidence.jpg',NULL,NULL,NULL,NULL,'IMAGE','image/jpeg','PENDING',0,sample_t0+interval '12 minutes',sample_t0+interval '12 minutes'
    WHERE NOT EXISTS (SELECT 1 FROM media WHERE mission_event_id=event_id_value AND alert_id=alert_id_value AND file_name='demo-smoke-evidence.jpg');

    -- Web Push tables are archived by V45; AlertRecipient remains the
    -- notification history in the mission-only runtime.

    INSERT INTO schedule_execution(schedule_id,scheduled_at,mission_id,idempotency_key,status,attempt,error_message,created_at,completed_at)
    SELECT schedule_id_value,sample_t0,mission_id_value,'demo-schedule-execution-001','FAILED',1,'MAP_BUNDLE_NOT_PROVISIONED',sample_t0,sample_t0+interval '15 minutes'
    WHERE NOT EXISTS (SELECT 1 FROM schedule_execution WHERE idempotency_key='demo-schedule-execution-001');
    -- Schedule outbox is archived by V45; ScheduleExecution remains the
    -- public schedule history and points to the sample Mission.

    INSERT INTO security_audit_event(event_id,actor_account_id,action,target_type,target_id,outcome,reason,occurred_at,correlation_id)
    SELECT '00000000-0000-0000-0000-000000000471',owner_id,'SEED_SAMPLE_DATA','HOUSE',house_id_value::text,'SUCCESS','Non-production demo data',sample_t0,'demo-seed-v47'
    WHERE NOT EXISTS (SELECT 1 FROM security_audit_event WHERE correlation_id='demo-seed-v47');
    INSERT INTO system_setting(setting_key,setting_value,revision)
    VALUES ('maintenance.message','Demo environment - sample data only',0)
    ON CONFLICT (setting_key) DO NOTHING;
    -- Final invariants make a partial/foreign seed fail closed instead of
    -- silently connecting an Alert, Event or Recipient across Houses.
    IF EXISTS (
        SELECT 1 FROM alert a
        JOIN mission_event e ON e.mission_event_id=a.mission_event_id
        JOIN mission m ON m.mission_id=e.mission_id
        JOIN robot r ON r.robot_id=m.robot_id
        JOIN zone z ON z.zone_id=a.zone_id
        JOIN map mp ON mp.map_id=z.map_id
        WHERE a.dedupe_key='demo-alert-smoke-001'
          AND (a.house_id<>r.house_id OR mp.house_id<>r.house_id OR e.robot_id<>r.robot_id)
    ) THEN RAISE EXCEPTION 'V47 sample Alert/Event/Zone/Robot House references are inconsistent'; END IF;
    IF EXISTS (
        SELECT 1 FROM alert_recipient ar
        JOIN alert a ON a.alert_id=ar.alert_id
        JOIN house_member hm ON hm.house_member_id=ar.house_member_id
        WHERE a.dedupe_key='demo-alert-smoke-001' AND hm.house_id<>a.house_id
    ) THEN RAISE EXCEPTION 'V47 sample AlertRecipient is outside the Alert House'; END IF;
    IF EXISTS (
        SELECT 1 FROM mission m
        JOIN robot r ON r.robot_id=m.robot_id
        JOIN workflow w ON w.workflow_id=m.workflow_id
        JOIN schedule s ON s.schedule_id=m.schedule_id
        WHERE m.request_key='demo-mission-001'
          AND (r.house_id<>w.house_id OR s.house_id<>r.house_id OR s.workflow_id<>m.workflow_id)
    ) THEN RAISE EXCEPTION 'V47 sample Mission, Robot, Workflow and Schedule references are inconsistent'; END IF;
    IF EXISTS (
        SELECT 1 FROM schedule_execution se
        JOIN mission m ON m.mission_id=se.mission_id
        WHERE se.idempotency_key='demo-schedule-execution-001' AND m.schedule_id<>se.schedule_id
    ) THEN RAISE EXCEPTION 'V47 sample ScheduleExecution does not match Mission Schedule'; END IF;
    IF EXISTS (
        SELECT 1 FROM media md
        JOIN alert a ON a.alert_id=md.alert_id
        JOIN mission_event e ON e.mission_event_id=md.mission_event_id
        WHERE md.file_name='demo-smoke-evidence.jpg'
          AND (a.mission_event_id<>e.mission_event_id OR a.house_id<>(SELECT r.house_id FROM mission m JOIN robot r ON r.robot_id=m.robot_id WHERE m.mission_id=e.mission_id))
    ) THEN RAISE EXCEPTION 'V47 sample Media does not match Alert/Event House context'; END IF;
END $$;






