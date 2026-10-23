-- Core workflow catalogue seed.
--
-- Only Flow 1 has a supplied business diagram.  It is intentionally seeded as
-- DRAFT: the current workflow runtime does not yet have a persisted loop/edge
-- contract for "repeat for all zones", and the shared-library v1 publisher
-- currently validates NAVIGATE-only blueprints.  Keeping this as DRAFT avoids
-- exposing an apparently runnable but incomplete workflow to Houses.
--
-- This migration is data-only and does not modify existing tables or rows.
DO $$
DECLARE
    definition_id_value bigint;
BEGIN
    INSERT INTO workflow_definition(definition_key, name, created_at)
    VALUES ('core-full-house-security-fire-patrol',
            'Flow 1 - Full House Security & Fire Patrol',
            now())
    ON CONFLICT (definition_key) DO UPDATE
        SET name = EXCLUDED.name
    RETURNING definition_id INTO definition_id_value;

    IF definition_id_value IS NULL THEN
        SELECT definition_id INTO definition_id_value
        FROM workflow_definition
        WHERE definition_key = 'core-full-house-security-fire-patrol';
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM workflow_version
        WHERE definition_id = definition_id_value AND version_no = 1
    ) THEN
        INSERT INTO workflow_version(
            definition_id, version_no, status, definition_document, created_at
        ) VALUES (
            definition_id_value,
            1,
            'DRAFT',
            '{
              "workflow": {
                "name": "Flow 1 - Full House Security & Fire Patrol",
                "description": "Tuần tra toàn bộ khu vực, kiểm tra cháy và người lạ theo 12 bước; lặp lại cho từng zone.",
                "workflowType": "SECURITY_FIRE_PATROL",
                "template": true,
                "variableContract": {}
              },
              "businessFlow": [
                {"step": 1, "key": "START_PATROL", "name": "Start Patrol", "action": "LOG_EVENT", "eventType": "PATROL_STARTED", "next": "NAVIGATE_TO_ZONE"},
                {"step": 2, "key": "NAVIGATE_TO_ZONE", "name": "Navigate to Zone", "action": "PATROL_ZONE", "next": "INSPECT_ENVIRONMENT"},
                {"step": 3, "key": "INSPECT_ENVIRONMENT", "name": "Inspect Environment", "action": "READ_ENVIRONMENT", "next": "CHECK_FIRE"},
                {"step": 4, "key": "CHECK_FIRE", "name": "Check Fire", "action": "CHECK_IF", "onTrue": "CAPTURE_FIRE_EVIDENCE", "onFalse": "CHECK_UNKNOWN_PERSON"},
                {"step": 5, "key": "CAPTURE_FIRE_EVIDENCE", "name": "Capture Evidence", "action": "CAPTURE_MEDIA", "next": "SOUND_FIRE_ALARM"},
                {"step": 5, "key": "SOUND_FIRE_ALARM", "name": "Sound Alarm", "action": "PLAY_AUDIO", "next": "SEND_FIRE_ALERT"},
                {"step": 5, "key": "SEND_FIRE_ALERT", "name": "Send Fire Alert", "action": "PUSH_ALERT", "next": "CHECK_NEXT_ZONE"},
                {"step": 6, "key": "CHECK_UNKNOWN_PERSON", "name": "Check for Unknown Person", "action": "CHECK_IF", "onTrue": "CAPTURE_INTRUDER_EVIDENCE", "onFalse": "CONTINUE_PATROL"},
                {"step": 7, "key": "CAPTURE_INTRUDER_EVIDENCE", "name": "Capture Evidence", "action": "CAPTURE_MEDIA", "next": "SOUND_INTRUDER_ALARM"},
                {"step": 7, "key": "SOUND_INTRUDER_ALARM", "name": "Sound Alarm", "action": "PLAY_AUDIO", "next": "SEND_INTRUDER_ALERT"},
                {"step": 7, "key": "SEND_INTRUDER_ALERT", "name": "Send Intruder Alert", "action": "PUSH_ALERT", "next": "CHECK_NEXT_ZONE"},
                {"step": 8, "key": "CONTINUE_PATROL", "name": "Continue Patrol", "action": "LOG_EVENT", "next": "CHECK_NEXT_ZONE"},
                {"step": 9, "key": "CHECK_NEXT_ZONE", "name": "Check Next Zone", "action": "CHECK_IF", "onTrue": "NAVIGATE_TO_ZONE", "onFalse": "ALL_ZONES_COMPLETE"},
                {"step": 10, "key": "REPEAT_PATROL", "name": "Repeat Patrol", "action": "LOOP", "when": "remainingZones > 0", "target": "NAVIGATE_TO_ZONE"},
                {"step": 11, "key": "ALL_ZONES_COMPLETE", "name": "All Zones Complete", "action": "LOG_EVENT", "eventType": "ALL_ZONES_COMPLETE", "next": "MISSION_COMPLETED"},
                {"step": 12, "key": "MISSION_COMPLETED", "name": "Mission Completed", "action": "LOG_EVENT", "eventType": "MISSION_COMPLETED", "terminal": true}
              ],
              "parameters": {
                "patrolZone": "ZONE_KEY"
              },
              "tasks": [
                {
                  "task": {
                    "name": "Full house patrol",
                    "taskType": "PATROL",
                    "description": "Thực thi một vòng kiểm tra và chuyển sang zone tiếp theo.",
                    "required": true,
                    "status": "ENABLED"
                  },
                  "steps": [
                    {
                      "name": "Start patrol",
                      "stepType": "NAVIGATE",
                      "action": "PATROL_ZONE",
                      "description": "Bắt đầu tuần tra zone hiện tại.",
                      "timeoutSeconds": 900,
                      "retryCount": 1,
                      "retryDelaySeconds": 5,
                      "status": "ENABLED",
                      "staticConfig": {
                        "schemaVersion": 1,
                        "zoneKey": {"$parameter": "patrolZone"},
                        "pathPattern": "ZIGZAG",
                        "coverageRequired": 100
                      },
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Inspect environment",
                      "stepType": "SENSE_AND_DETECT",
                      "action": "READ_ENVIRONMENT",
                      "description": "Đọc cảm biến môi trường và kiểm tra dấu hiệu cháy.",
                      "timeoutSeconds": 60,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {
                        "schemaVersion": 1,
                        "sensors": ["SMOKE", "TEMPERATURE"],
                        "durationSeconds": 5,
                        "sampleIntervalMs": 500
                      },
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Check fire",
                      "stepType": "CONDITION",
                      "action": "CHECK_IF",
                      "description": "Nếu phát hiện cháy thì chụp bằng chứng và phát cảnh báo cháy.",
                      "timeoutSeconds": 10,
                      "retryCount": 0,
                      "retryDelaySeconds": 0,
                      "status": "ENABLED",
                      "staticConfig": {
                        "schemaVersion": 1,
                        "leftOperand": "fireDetected",
                        "operator": "EQ",
                        "rightOperand": true,
                        "onTrue": "Capture fire evidence",
                        "onFalse": "Check unknown person"
                      },
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Capture fire evidence",
                      "stepType": "EXECUTE_ACTION",
                      "action": "CAPTURE_MEDIA",
                      "description": "Chụp bằng chứng khi phát hiện cháy.",
                      "timeoutSeconds": 60,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "SNAPSHOT", "storageRequired": true},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Sound fire alarm",
                      "stepType": "EXECUTE_ACTION",
                      "action": "PLAY_AUDIO",
                      "description": "Phát còi/cảnh báo cháy.",
                      "timeoutSeconds": 30,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "SIREN"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Send fire alert",
                      "stepType": "NOTIFY",
                      "action": "PUSH_ALERT",
                      "description": "Gửi cảnh báo cháy tới thành viên House.",
                      "timeoutSeconds": 30,
                      "retryCount": 3,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {
                        "schemaVersion": 1,
                        "alertType": "FIRE_DETECTED",
                        "severity": "CRITICAL",
                        "message": "Robot phát hiện dấu hiệu cháy trong khu vực tuần tra."
                      },
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Check unknown person",
                      "stepType": "CONDITION",
                      "action": "CHECK_IF",
                      "description": "Nếu phát hiện người lạ thì chụp bằng chứng và phát cảnh báo xâm nhập.",
                      "timeoutSeconds": 10,
                      "retryCount": 0,
                      "retryDelaySeconds": 0,
                      "status": "ENABLED",
                      "staticConfig": {
                        "schemaVersion": 1,
                        "leftOperand": "unknownPersonDetected",
                        "operator": "EQ",
                        "rightOperand": true,
                        "onTrue": "Capture intruder evidence",
                        "onFalse": "Continue patrol"
                      },
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Capture intruder evidence",
                      "stepType": "EXECUTE_ACTION",
                      "action": "CAPTURE_MEDIA",
                      "description": "Chụp bằng chứng khi phát hiện người lạ.",
                      "timeoutSeconds": 60,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "SNAPSHOT", "storageRequired": true},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Sound intruder alarm",
                      "stepType": "EXECUTE_ACTION",
                      "action": "PLAY_AUDIO",
                      "description": "Phát cảnh báo xâm nhập.",
                      "timeoutSeconds": 30,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "SIREN"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Send intruder alert",
                      "stepType": "NOTIFY",
                      "action": "PUSH_ALERT",
                      "description": "Gửi cảnh báo người lạ tới thành viên House.",
                      "timeoutSeconds": 30,
                      "retryCount": 3,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {
                        "schemaVersion": 1,
                        "alertType": "INTRUDER_DETECTED",
                        "severity": "HIGH",
                        "message": "Robot phát hiện người lạ trong khu vực tuần tra."
                      },
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Continue patrol",
                      "stepType": "NOTIFY",
                      "action": "LOG_EVENT",
                      "description": "Ghi nhận không có cháy hoặc người lạ và tiếp tục tuần tra.",
                      "timeoutSeconds": 10,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {
                        "schemaVersion": 1,
                        "eventType": "PATROL_ZONE_CLEARED",
                        "severity": "INFO",
                        "description": "Zone đã kiểm tra, chuyển sang zone tiếp theo."
                      },
                      "inputContract": {},
                      "outputMapping": {}
                    }
                  ]
                }
              ]
            }'::jsonb,
            now()
        );
    END IF;
END $$;

-- Flow 9: Member voice command listener.
DO $$
DECLARE
    definition_id_value bigint;
BEGIN
    INSERT INTO workflow_definition(definition_key, name, created_at)
    VALUES ('core-member-voice-command-listener',
            'Flow 9 - Member Voice Command Listener',
            now())
    ON CONFLICT (definition_key) DO UPDATE
        SET name = EXCLUDED.name
    RETURNING definition_id INTO definition_id_value;

    IF definition_id_value IS NULL THEN
        SELECT definition_id INTO definition_id_value
        FROM workflow_definition
        WHERE definition_key = 'core-member-voice-command-listener';
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM workflow_version
        WHERE definition_id = definition_id_value AND version_no = 1
    ) THEN
        INSERT INTO workflow_version(
            definition_id, version_no, status, definition_document, created_at
        ) VALUES (
            definition_id_value,
            1,
            'DRAFT',
            '{
              "workflow": {
                "name": "Flow 9 - Member Voice Command Listener",
                "description": "Robot liên tục lắng nghe voice command của thành viên House, validate, thực thi lệnh hợp lệ và ghi log kết quả.",
                "workflowType": "MEMBER_VOICE_COMMAND_LISTENER",
                "template": true,
                "variableContract": {}
              },
              "voiceCommandPolicy": {
                "continuous": true,
                "memberAuthorizationRequired": true,
                "invalidCommandPolicy": "ASK_AGAIN",
                "audioAlarm": false
              },
              "businessFlow": [
                {"step": 1, "key": "LISTEN_FOR_VOICE_COMMAND", "name": "Listen for Voice Command", "action": "RECEIVE_COMMAND", "inputType": "VOICE", "next": "PROCESS_AUDIO"},
                {"step": 2, "key": "PROCESS_AUDIO", "name": "Process Audio", "action": "RECEIVE_COMMAND", "inputType": "VOICE", "mode": "AUDIO_PROCESSING", "next": "RECOGNIZE_COMMAND"},
                {"step": 3, "key": "RECOGNIZE_COMMAND", "name": "Recognize Command", "action": "RECEIVE_COMMAND", "inputType": "VOICE", "mode": "SPEECH_TO_COMMAND", "next": "VALIDATE_COMMAND"},
                {"step": 4, "key": "VALIDATE_COMMAND", "name": "Validate Command", "action": "CHECK_IF", "onTrue": "EXECUTE_MEMBER_COMMAND", "onFalse": "IGNORE_OR_ASK_AGAIN"},
                {"step": 5, "key": "EXECUTE_MEMBER_COMMAND", "name": "Execute Member Command", "action": "RECEIVE_COMMAND", "mode": "COMMAND_DISPATCH", "next": "LOG_COMMAND_AND_RESPONSE"},
                {"step": 6, "key": "LOG_COMMAND_AND_RESPONSE", "name": "Log Command and Response", "action": "LOG_EVENT", "eventType": "MEMBER_COMMAND_EXECUTED", "next": "CONTINUE_LISTENING"},
                {"step": 7, "key": "IGNORE_OR_ASK_AGAIN", "name": "Ignore or Ask Again", "action": "PLAY_AUDIO", "mode": "TTS", "next": "CONTINUE_LISTENING"},
                {"step": 8, "key": "CONTINUE_LISTENING", "name": "Continue Listening", "action": "LOOP", "target": "LISTEN_FOR_VOICE_COMMAND", "terminal": false}
              ],
              "parameters": {},
              "tasks": [
                {
                  "task": {
                    "name": "Member voice command listener",
                    "taskType": "VOICE_COMMAND",
                    "description": "Lắng nghe liên tục và chỉ thực thi command đã được validate/authorize.",
                    "required": true,
                    "status": "ENABLED"
                  },
                  "steps": [
                    {
                      "name": "Listen for voice command",
                      "stepType": "COMMUNICATE",
                      "action": "RECEIVE_COMMAND",
                      "description": "Robot lắng nghe voice command từ member.",
                      "timeoutSeconds": 86400,
                      "retryCount": 0,
                      "retryDelaySeconds": 0,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "inputType": "VOICE", "continuous": true},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Process audio",
                      "stepType": "COMMUNICATE",
                      "action": "RECEIVE_COMMAND",
                      "description": "Thu và xử lý audio đầu vào.",
                      "timeoutSeconds": 60,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "inputType": "VOICE", "mode": "AUDIO_PROCESSING"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Recognize command",
                      "stepType": "COMMUNICATE",
                      "action": "RECEIVE_COMMAND",
                      "description": "Chuyển speech thành command có cấu trúc.",
                      "timeoutSeconds": 60,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "inputType": "VOICE", "mode": "SPEECH_TO_COMMAND"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Validate command",
                      "stepType": "CONDITION",
                      "action": "CHECK_IF",
                      "description": "Kiểm tra command hợp lệ, được hỗ trợ và đã được authorization.",
                      "timeoutSeconds": 10,
                      "retryCount": 0,
                      "retryDelaySeconds": 0,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "leftOperand": "commandAuthorizedAndSupported", "operator": "EQ", "rightOperand": true, "onTrue": "Execute member command", "onFalse": "Ignore or ask again"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Execute member command",
                      "stepType": "COMMUNICATE",
                      "action": "RECEIVE_COMMAND",
                      "description": "Dispatch command hợp lệ tới runtime/robot sau khi đã authorization.",
                      "timeoutSeconds": 300,
                      "retryCount": 1,
                      "retryDelaySeconds": 5,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "inputType": "VOICE", "mode": "COMMAND_DISPATCH", "requiresMemberAuthorization": true},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Log command and response",
                      "stepType": "NOTIFY",
                      "action": "LOG_EVENT",
                      "description": "Ghi command, execution result và response.",
                      "timeoutSeconds": 30,
                      "retryCount": 2,
                      "retryDelaySeconds": 5,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "eventType": "MEMBER_COMMAND_EXECUTED", "severity": "INFO", "description": "Member voice command, authorization decision, execution result and response recorded."},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Ignore or ask again",
                      "stepType": "EXECUTE_ACTION",
                      "action": "PLAY_AUDIO",
                      "description": "Bỏ qua command không hợp lệ hoặc yêu cầu member nói lại.",
                      "timeoutSeconds": 30,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "TTS", "content": "Tôi chưa hiểu yêu cầu. Vui lòng nói lại."},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Continue listening",
                      "stepType": "CONDITION",
                      "action": "WAIT",
                      "description": "Quay lại vòng lắng nghe command tiếp theo.",
                      "timeoutSeconds": 86400,
                      "retryCount": 0,
                      "retryDelaySeconds": 0,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "durationSeconds": 1, "loopTarget": "Listen for voice command"},
                      "inputContract": {},
                      "outputMapping": {}
                    }
                  ]
                }
              ]
            }'::jsonb,
            now()
        );
    END IF;
END $$;

-- Flow 8: Visitor greeting and handling.
DO $$
DECLARE
    definition_id_value bigint;
BEGIN
    INSERT INTO workflow_definition(definition_key, name, created_at)
    VALUES ('core-visitor-greeting-handling',
            'Flow 8 - Visitor Greeting & Handling',
            now())
    ON CONFLICT (definition_key) DO UPDATE
        SET name = EXCLUDED.name
    RETURNING definition_id INTO definition_id_value;

    IF definition_id_value IS NULL THEN
        SELECT definition_id INTO definition_id_value
        FROM workflow_definition
        WHERE definition_key = 'core-visitor-greeting-handling';
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM workflow_version
        WHERE definition_id = definition_id_value AND version_no = 1
    ) THEN
        INSERT INTO workflow_version(
            definition_id, version_no, status, definition_document, created_at
        ) VALUES (
            definition_id_value,
            1,
            'DRAFT',
            '{
              "workflow": {
                "name": "Flow 8 - Visitor Greeting & Handling",
                "description": "Phát hiện khách tại cửa, greeting, lắng nghe phản hồi, báo homeowner và xử lý intercom session.",
                "workflowType": "VISITOR_GREETING_HANDLING",
                "template": true,
                "variableContract": {}
              },
              "visitorPolicy": {
                "silentAlertOnNoResponse": true,
                "audioAlarm": false,
                "intercomRequiredForResponse": true
              },
              "businessFlow": [
                {"step": 1, "key": "DETECT_MOTION_AT_DOOR", "name": "Detect Motion at Door", "action": "ANALYZE_VISION", "mode": "MOTION", "next": "VERIFY_PERSON_PRESENCE"},
                {"step": 2, "key": "VERIFY_PERSON_PRESENCE", "name": "Verify Person Presence", "action": "CHECK_IF", "onTrue": "PLAY_GREETING", "onFalse": "END_NO_PERSON"},
                {"step": 3, "key": "PLAY_GREETING", "name": "Play Pre-recorded Greeting", "action": "PLAY_AUDIO", "mode": "WONDERECHO_PRESET", "next": "LISTEN_FOR_RESPONSE"},
                {"step": 4, "key": "LISTEN_FOR_RESPONSE", "name": "Listen for Visitor Response", "action": "RECEIVE_COMMAND", "inputType": "VOICE", "next": "RESPONSE_RECEIVED"},
                {"step": 5, "key": "RESPONSE_RECEIVED", "name": "Response Received?", "action": "CHECK_IF", "onTrue": "CAPTURE_VISITOR_PHOTO", "onFalse": "TRIGGER_SILENT_VISITOR_ALERT"},
                {"step": 6, "key": "CAPTURE_VISITOR_PHOTO", "name": "Capture Visitor Photo", "action": "CAPTURE_MEDIA", "mode": "SNAPSHOT", "next": "NOTIFY_HOMEOWNER"},
                {"step": 7, "key": "NOTIFY_HOMEOWNER", "name": "Notify Homeowner and Stream Camera", "actions": ["PUSH_ALERT", "CAPTURE_MEDIA"], "mode": "STREAM", "next": "ESTABLISH_TWO_WAY_VOICE"},
                {"step": 8, "key": "ESTABLISH_TWO_WAY_VOICE", "name": "Establish 2-Way Voice Call", "action": "RECEIVE_COMMAND", "inputType": "VOICE", "mode": "TWO_WAY_VOICE", "next": "LOG_INTERCOM_SESSION"},
                {"step": 9, "key": "LOG_INTERCOM_SESSION", "name": "Log Intercom Session and End", "action": "LOG_EVENT", "eventType": "INTERCOM_SESSION_ENDED", "terminal": true},
                {"step": 10, "key": "TRIGGER_SILENT_VISITOR_ALERT", "name": "Trigger Silent Visitor Alert", "action": "PUSH_ALERT", "alertType": "SILENT_VISITOR_ALERT", "next": "LOG_INTERCOM_SESSION"}
              ],
              "parameters": {},
              "tasks": [
                {
                  "task": {
                    "name": "Visitor greeting and handling",
                    "taskType": "VISITOR_INTERCOM",
                    "description": "Xử lý visitor tại cửa và kết thúc interaction an toàn.",
                    "required": true,
                    "status": "ENABLED"
                  },
                  "steps": [
                    {
                      "name": "Detect motion at door",
                      "stepType": "SENSE_AND_DETECT",
                      "action": "ANALYZE_VISION",
                      "description": "Phát hiện motion gần cửa ra vào.",
                      "timeoutSeconds": 60,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "MOTION"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Verify person presence",
                      "stepType": "CONDITION",
                      "action": "CHECK_IF",
                      "description": "Xác nhận có người tại cửa.",
                      "timeoutSeconds": 10,
                      "retryCount": 0,
                      "retryDelaySeconds": 0,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "leftOperand": "personPresent", "operator": "EQ", "rightOperand": true, "onTrue": "Play greeting", "onFalse": "Log intercom session"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Play pre-recorded greeting",
                      "stepType": "EXECUTE_ACTION",
                      "action": "PLAY_AUDIO",
                      "description": "Phát lời chào đã ghi âm.",
                      "timeoutSeconds": 30,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "WONDERECHO_PRESET"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Listen for visitor response",
                      "stepType": "COMMUNICATE",
                      "action": "RECEIVE_COMMAND",
                      "description": "Lắng nghe phản hồi bằng giọng nói.",
                      "timeoutSeconds": 30,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "inputType": "VOICE"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Check response received",
                      "stepType": "CONDITION",
                      "action": "CHECK_IF",
                      "description": "Xác định visitor có trả lời hay không.",
                      "timeoutSeconds": 10,
                      "retryCount": 0,
                      "retryDelaySeconds": 0,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "leftOperand": "responseReceived", "operator": "EQ", "rightOperand": true, "onTrue": "Capture visitor photo", "onFalse": "Trigger silent visitor alert"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Capture visitor photo",
                      "stepType": "EXECUTE_ACTION",
                      "action": "CAPTURE_MEDIA",
                      "description": "Chụp ảnh visitor để nhận diện hoặc lưu hồ sơ.",
                      "timeoutSeconds": 60,
                      "retryCount": 2,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "SNAPSHOT", "storageRequired": true},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Notify homeowner and stream camera",
                      "stepType": "NOTIFY",
                      "action": "PUSH_ALERT",
                      "description": "Báo homeowner và mở camera stream để remote viewing.",
                      "timeoutSeconds": 60,
                      "retryCount": 3,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "alertType": "VISITOR_DETECTED", "severity": "INFO", "message": "Có visitor đang chờ tại cửa.", "recipientScope": "HOUSE_MEMBERS", "startCameraStream": true},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Establish two-way voice call",
                      "stepType": "COMMUNICATE",
                      "action": "RECEIVE_COMMAND",
                      "description": "Thiết lập voice channel hai chiều giữa homeowner và visitor.",
                      "timeoutSeconds": 1800,
                      "retryCount": 1,
                      "retryDelaySeconds": 5,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "inputType": "VOICE", "mode": "TWO_WAY_VOICE"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Trigger silent visitor alert",
                      "stepType": "NOTIFY",
                      "action": "PUSH_ALERT",
                      "description": "Gửi silent visitor alert, không phát audible alarm.",
                      "timeoutSeconds": 30,
                      "retryCount": 3,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "alertType": "SILENT_VISITOR_ALERT", "severity": "MEDIUM", "message": "Có visitor tại cửa nhưng chưa nhận được phản hồi.", "recipientScope": "HOUSE_MEMBERS", "audioAlarm": false},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Log intercom session and end",
                      "stepType": "NOTIFY",
                      "action": "LOG_EVENT",
                      "description": "Ghi intercom session và kết thúc interaction.",
                      "timeoutSeconds": 30,
                      "retryCount": 2,
                      "retryDelaySeconds": 5,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "eventType": "INTERCOM_SESSION_ENDED", "severity": "INFO", "description": "Visitor interaction and intercom session were recorded and ended."},
                      "inputContract": {},
                      "outputMapping": {}
                    }
                  ]
                }
              ]
            }'::jsonb,
            now()
        );
    END IF;
END $$;

-- Flow 7: Stationary gate sentry watch.
DO $$
DECLARE
    definition_id_value bigint;
BEGIN
    INSERT INTO workflow_definition(definition_key, name, created_at)
    VALUES ('core-stationary-gate-sentry-watch',
            'Flow 7 - Stationary Gate Sentry Watch',
            now())
    ON CONFLICT (definition_key) DO UPDATE
        SET name = EXCLUDED.name
    RETURNING definition_id INTO definition_id_value;

    IF definition_id_value IS NULL THEN
        SELECT definition_id INTO definition_id_value
        FROM workflow_definition
        WHERE definition_key = 'core-stationary-gate-sentry-watch';
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM workflow_version
        WHERE definition_id = definition_id_value AND version_no = 1
    ) THEN
        INSERT INTO workflow_version(
            definition_id, version_no, status, definition_document, created_at
        ) VALUES (
            definition_id_value,
            1,
            'DRAFT',
            '{
              "workflow": {
                "name": "Flow 7 - Stationary Gate Sentry Watch",
                "description": "Robot đứng tại gate, liên tục theo dõi motion và gửi alert khi phát hiện hoạt động đáng ngờ.",
                "workflowType": "STATIONARY_GATE_SENTRY",
                "template": true,
                "variableContract": {}
              },
              "watchPolicy": {
                "mode": "CONTINUOUS",
                "stationary": true,
                "audioAlarm": false,
                "loop": "MONITOR_SURROUNDINGS"
              },
              "businessFlow": [
                {"step": 1, "key": "MOVE_TO_GATE", "name": "Move to Gate", "action": "MOVE_TO_POINT", "next": "MONITOR_SURROUNDINGS"},
                {"step": 2, "key": "MONITOR_SURROUNDINGS", "name": "Monitor Surroundings", "action": "ANALYZE_VISION", "mode": "MOTION", "next": "MOTION_DETECTED"},
                {"step": 3, "key": "MOTION_DETECTED", "name": "Motion Detected?", "action": "CHECK_IF", "onTrue": "CAPTURE_MOTION_IMAGE", "onFalse": "CONTINUE_WATCHING"},
                {"step": 4, "key": "CAPTURE_MOTION_IMAGE", "name": "Capture Image", "action": "CAPTURE_MEDIA", "mode": "SNAPSHOT", "next": "SEND_MOTION_ALERT"},
                {"step": 5, "key": "SEND_MOTION_ALERT", "name": "Send Alert", "action": "PUSH_ALERT", "alertType": "GATE_MOTION_DETECTED", "recipientScope": "HOUSE_MEMBERS", "next": "LOG_MOTION_EVENT"},
                {"step": 6, "key": "LOG_MOTION_EVENT", "name": "Log Event", "action": "LOG_EVENT", "eventType": "GATE_MOTION_DETECTED", "next": "CONTINUE_WATCHING"},
                {"step": 7, "key": "CONTINUE_WATCHING", "name": "Continue Watching", "action": "LOOP", "target": "MONITOR_SURROUNDINGS", "terminal": false}
              ],
              "parameters": {
                "gatePoint": "ENDPOINT_KEY"
              },
              "tasks": [
                {
                  "task": {
                    "name": "Gate sentry watch",
                    "taskType": "SENTRY_WATCH",
                    "description": "Theo dõi liên tục quanh gate cho tới khi bị dừng hoặc hủy.",
                    "required": true,
                    "status": "ENABLED"
                  },
                  "steps": [
                    {
                      "name": "Move to gate",
                      "stepType": "NAVIGATE",
                      "action": "MOVE_TO_POINT",
                      "description": "Di chuyển tới gate được cấu hình.",
                      "timeoutSeconds": 900,
                      "retryCount": 2,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "endpointKey": {"$parameter": "gatePoint"}},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Monitor surroundings",
                      "stepType": "SENSE_AND_DETECT",
                      "action": "ANALYZE_VISION",
                      "description": "Liên tục phân tích motion quanh gate.",
                      "timeoutSeconds": 3600,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "MOTION", "continuous": true},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Check motion detected",
                      "stepType": "CONDITION",
                      "action": "CHECK_IF",
                      "description": "Xác định có motion cần ghi nhận hay không.",
                      "timeoutSeconds": 10,
                      "retryCount": 0,
                      "retryDelaySeconds": 0,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "leftOperand": "motionDetected", "operator": "EQ", "rightOperand": true, "onTrue": "Capture motion image", "onFalse": "Continue watching"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Capture motion image",
                      "stepType": "EXECUTE_ACTION",
                      "action": "CAPTURE_MEDIA",
                      "description": "Chụp image bằng chứng motion.",
                      "timeoutSeconds": 60,
                      "retryCount": 2,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "SNAPSHOT", "storageRequired": true},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Send gate motion alert",
                      "stepType": "NOTIFY",
                      "action": "PUSH_ALERT",
                      "description": "Gửi alert cho backend và thành viên House.",
                      "timeoutSeconds": 30,
                      "retryCount": 3,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "alertType": "GATE_MOTION_DETECTED", "severity": "MEDIUM", "message": "Phát hiện motion tại gate sentry point.", "recipientScope": "HOUSE_MEMBERS"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Log gate motion event",
                      "stepType": "NOTIFY",
                      "action": "LOG_EVENT",
                      "description": "Ghi timestamp và evidence reference của motion event.",
                      "timeoutSeconds": 30,
                      "retryCount": 2,
                      "retryDelaySeconds": 5,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "eventType": "GATE_MOTION_DETECTED", "severity": "MEDIUM", "description": "Gate motion evidence and alert status recorded."},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Continue watching",
                      "stepType": "CONDITION",
                      "action": "WAIT",
                      "description": "Tiếp tục vòng giám sát quanh gate; chỉ kết thúc khi bị stop/cancel.",
                      "timeoutSeconds": 86400,
                      "retryCount": 0,
                      "retryDelaySeconds": 0,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "durationSeconds": 1, "loopTarget": "Monitor surroundings"},
                      "inputContract": {},
                      "outputMapping": {}
                    }
                  ]
                }
              ]
            }'::jsonb,
            now()
        );
    END IF;
END $$;

-- Flow 6: Post-alarm re-check and investigation.
DO $$
DECLARE
    definition_id_value bigint;
BEGIN
    INSERT INTO workflow_definition(definition_key, name, created_at)
    VALUES ('core-post-alarm-recheck-investigation',
            'Flow 6 - Post-Alarm Re-check & Investigation',
            now())
    ON CONFLICT (definition_key) DO UPDATE
        SET name = EXCLUDED.name
    RETURNING definition_id INTO definition_id_value;

    IF definition_id_value IS NULL THEN
        SELECT definition_id INTO definition_id_value
        FROM workflow_definition
        WHERE definition_key = 'core-post-alarm-recheck-investigation';
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM workflow_version
        WHERE definition_id = definition_id_value AND version_no = 1
    ) THEN
        INSERT INTO workflow_version(
            definition_id, version_no, status, definition_document, created_at
        ) VALUES (
            definition_id_value,
            1,
            'DRAFT',
            '{
              "workflow": {
                "name": "Flow 6 - Post-Alarm Re-check & Investigation",
                "description": "Kiểm tra lại khu vực đáng ngờ sau alarm, điều tra motion/face và xác định tình trạng đã bình thường hay chưa.",
                "workflowType": "POST_ALARM_RECHECK",
                "template": true,
                "variableContract": {}
              },
              "businessFlow": [
                {"step": 1, "key": "RECEIVE_TRIGGER", "name": "Receive Trigger", "action": "RECEIVE_COMMAND", "inputType": "TEXT", "next": "MOVE_TO_SUSPICIOUS_AREA"},
                {"step": 2, "key": "MOVE_TO_SUSPICIOUS_AREA", "name": "Move to Suspicious Area", "action": "MOVE_TO_POINT", "next": "READ_SMOKE_AND_TEMPERATURE"},
                {"step": 3, "key": "READ_SMOKE_AND_TEMPERATURE", "name": "Read Smoke and Temperature", "action": "READ_ENVIRONMENT", "sensors": ["SMOKE", "TEMPERATURE"], "onTrue": "CHECK_ABNORMAL_CONDITION", "onFalse": "ANALYZE_MOTION"},
                {"step": 4, "key": "ANALYZE_MOTION", "name": "Analyze Motion", "action": "ANALYZE_VISION", "mode": "MOTION", "next": "CAPTURE_SNAPSHOT"},
                {"step": 5, "key": "CAPTURE_SNAPSHOT", "name": "Capture Snapshot", "action": "CAPTURE_MEDIA", "mode": "SNAPSHOT", "next": "ANALYZE_FACE"},
                {"step": 6, "key": "ANALYZE_FACE", "name": "Analyze Face", "action": "ANALYZE_VISION", "mode": "FACE_RECOGNITION", "next": "CHECK_ABNORMAL_CONDITION"},
                {"step": 7, "key": "CHECK_ABNORMAL_CONDITION", "name": "Check Abnormal Condition", "action": "CHECK_IF", "onTrue": "SEND_WARNING", "onFalse": "SEND_INFORMATION"},
                {"step": 8, "key": "SEND_WARNING", "name": "Send Warning", "action": "PUSH_ALERT", "alertType": "ABNORMAL_RECHECK_WARNING", "next": "LOG_ABNORMAL_RECHECK"},
                {"step": 9, "key": "LOG_ABNORMAL_RECHECK", "name": "Log Abnormal Re-check", "action": "LOG_EVENT", "eventType": "ABNORMAL_RECHECK", "next": "RETURN_HOME_ABNORMAL"},
                {"step": 10, "key": "RETURN_HOME_ABNORMAL", "name": "Auto Return to Home Point", "action": "DOCK", "next": "RECHECK_COMPLETED_ABNORMAL"},
                {"step": 11, "key": "RECHECK_COMPLETED_ABNORMAL", "name": "Re-check Completed", "action": "LOG_EVENT", "eventType": "ABNORMAL_RECHECK_COMPLETED", "terminal": true},
                {"step": 8, "key": "SEND_INFORMATION", "name": "Send Information", "action": "PUSH_ALERT", "alertType": "AREA_RETURNED_TO_NORMAL", "next": "LOG_AREA_RESOLVED"},
                {"step": 9, "key": "LOG_AREA_RESOLVED", "name": "Log Area Resolved", "action": "LOG_EVENT", "eventType": "AREA_RESOLVED", "next": "RETURN_HOME_RESOLVED"},
                {"step": 10, "key": "RETURN_HOME_RESOLVED", "name": "Auto Return to Home Point", "action": "DOCK", "next": "RECHECK_COMPLETED_RESOLVED"},
                {"step": 11, "key": "RECHECK_COMPLETED_RESOLVED", "name": "Re-check Completed", "action": "LOG_EVENT", "eventType": "RECHECK_COMPLETED", "terminal": true}
              ],
              "parameters": {
                "suspiciousArea": "ENDPOINT_KEY",
                "homePoint": "ENDPOINT_KEY"
              },
              "tasks": [
                {
                  "task": {
                    "name": "Post-alarm re-check",
                    "taskType": "INVESTIGATION",
                    "description": "Kiểm tra lại khu vực sau alarm và ghi kết quả điều tra.",
                    "required": true,
                    "status": "ENABLED"
                  },
                  "steps": [
                    {
                      "name": "Receive re-check trigger",
                      "stepType": "COMMUNICATE",
                      "action": "RECEIVE_COMMAND",
                      "description": "Nhận yêu cầu re-check khu vực đáng ngờ.",
                      "timeoutSeconds": 60,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "inputType": "TEXT"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Move to suspicious area",
                      "stepType": "NAVIGATE",
                      "action": "MOVE_TO_POINT",
                      "description": "Di chuyển tới khu vực đã phát alarm.",
                      "timeoutSeconds": 900,
                      "retryCount": 2,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "endpointKey": {"$parameter": "suspiciousArea"}},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Read smoke and temperature",
                      "stepType": "SENSE_AND_DETECT",
                      "action": "READ_ENVIRONMENT",
                      "description": "Đọc smoke và temperature tại khu vực đáng ngờ.",
                      "timeoutSeconds": 120,
                      "retryCount": 2,
                      "retryDelaySeconds": 5,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "sensors": ["SMOKE", "TEMPERATURE"], "durationSeconds": 10, "sampleIntervalMs": 500},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Analyze motion",
                      "stepType": "SENSE_AND_DETECT",
                      "action": "ANALYZE_VISION",
                      "description": "Phân tích chuyển động nếu cảm biến môi trường bình thường.",
                      "timeoutSeconds": 180,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "MOTION"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Capture investigation snapshot",
                      "stepType": "EXECUTE_ACTION",
                      "action": "CAPTURE_MEDIA",
                      "description": "Chụp snapshot phục vụ điều tra.",
                      "timeoutSeconds": 60,
                      "retryCount": 2,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "SNAPSHOT", "storageRequired": true},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Analyze face",
                      "stepType": "SENSE_AND_DETECT",
                      "action": "ANALYZE_VISION",
                      "description": "Phân tích face trong snapshot điều tra.",
                      "timeoutSeconds": 180,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "FACE_RECOGNITION"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Check abnormal condition",
                      "stepType": "CONDITION",
                      "action": "CHECK_IF",
                      "description": "Đánh giá tổng hợp sensor và kết quả điều tra.",
                      "timeoutSeconds": 10,
                      "retryCount": 0,
                      "retryDelaySeconds": 0,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "leftOperand": "abnormalConditionPersists", "operator": "EQ", "rightOperand": true, "onTrue": "Send warning", "onFalse": "Send information"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Send warning",
                      "stepType": "NOTIFY",
                      "action": "PUSH_ALERT",
                      "description": "Cảnh báo tình trạng bất thường vẫn còn.",
                      "timeoutSeconds": 30,
                      "retryCount": 3,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "alertType": "ABNORMAL_RECHECK_WARNING", "severity": "HIGH", "message": "Khu vực vẫn còn tình trạng bất thường sau khi re-check.", "recipientScope": "HOUSE_MEMBERS"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Log abnormal re-check",
                      "stepType": "NOTIFY",
                      "action": "LOG_EVENT",
                      "description": "Ghi kết quả abnormal re-check.",
                      "timeoutSeconds": 30,
                      "retryCount": 2,
                      "retryDelaySeconds": 5,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "eventType": "ABNORMAL_RECHECK", "severity": "HIGH", "description": "Abnormal condition persisted after post-alarm re-check."},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Send information",
                      "stepType": "NOTIFY",
                      "action": "PUSH_ALERT",
                      "description": "Thông báo khu vực đã trở về bình thường.",
                      "timeoutSeconds": 30,
                      "retryCount": 3,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "alertType": "AREA_RETURNED_TO_NORMAL", "severity": "INFO", "message": "Khu vực đã trở về trạng thái bình thường sau khi re-check.", "recipientScope": "HOUSE_MEMBERS"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Log area resolved",
                      "stepType": "NOTIFY",
                      "action": "LOG_EVENT",
                      "description": "Ghi nhận khu vực đã được xử lý.",
                      "timeoutSeconds": 30,
                      "retryCount": 2,
                      "retryDelaySeconds": 5,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "eventType": "AREA_RESOLVED", "severity": "INFO", "description": "Suspicious area returned to normal after re-check."},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Auto return to home point",
                      "stepType": "NAVIGATE",
                      "action": "DOCK",
                      "description": "Quay về home point/trạm sạc.",
                      "timeoutSeconds": 900,
                      "retryCount": 2,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "dockEndpointKey": {"$parameter": "homePoint"}},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Re-check completed",
                      "stepType": "NOTIFY",
                      "action": "LOG_EVENT",
                      "description": "Đánh dấu post-alarm re-check hoàn tất.",
                      "timeoutSeconds": 10,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "eventType": "RECHECK_COMPLETED", "severity": "INFO", "description": "Post-alarm re-check completed after returning home."},
                      "inputContract": {},
                      "outputMapping": {}
                    }
                  ]
                }
              ]
            }'::jsonb,
            now()
        );
    END IF;
END $$;

-- Flow 5: Night-time silent patrol.
DO $$
DECLARE
    definition_id_value bigint;
BEGIN
    INSERT INTO workflow_definition(definition_key, name, created_at)
    VALUES ('core-night-time-silent-patrol',
            'Flow 5 - Night Time Silent Patrol',
            now())
    ON CONFLICT (definition_key) DO UPDATE
        SET name = EXCLUDED.name
    RETURNING definition_id INTO definition_id_value;

    IF definition_id_value IS NULL THEN
        SELECT definition_id INTO definition_id_value
        FROM workflow_definition
        WHERE definition_key = 'core-night-time-silent-patrol';
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM workflow_version
        WHERE definition_id = definition_id_value AND version_no = 1
    ) THEN
        INSERT INTO workflow_version(
            definition_id, version_no, status, definition_document, created_at
        ) VALUES (
            definition_id_value,
            1,
            'DRAFT',
            '{
              "workflow": {
                "name": "Flow 5 - Night Time Silent Patrol",
                "description": "Tuần tra ban đêm không phát âm thanh; ghi nhận fire hazard và cảnh báo xâm nhập bằng notification.",
                "workflowType": "NIGHT_TIME_SILENT_PATROL",
                "template": true,
                "variableContract": {}
              },
              "silentPolicy": {
                "audioAlarm": false,
                "fireEvidenceMode": "VIDEO",
                "intruderEvidenceMode": "SNAPSHOT"
              },
              "businessFlow": [
                {"step": 1, "key": "START_NIGHT_PATROL", "name": "Start Night Patrol", "action": "LOG_EVENT", "eventType": "NIGHT_PATROL_STARTED", "next": "NAVIGATE_TO_ZONE"},
                {"step": 2, "key": "NAVIGATE_TO_ZONE", "name": "Navigate to Zone", "action": "PATROL_ZONE", "next": "CHECK_TEMPERATURE_OR_SMOKE"},
                {"step": 3, "key": "CHECK_TEMPERATURE_OR_SMOKE", "name": "Check Temperature or Smoke", "action": "READ_ENVIRONMENT", "sensors": ["TEMPERATURE", "SMOKE"], "onTrue": "CAPTURE_FIRE_VIDEO", "onFalse": "DETECT_UNKNOWN_PERSON"},
                {"step": 4, "key": "CAPTURE_FIRE_VIDEO", "name": "Capture Video", "action": "CAPTURE_MEDIA", "mode": "VIDEO", "next": "SEND_FIRE_ALERT_AND_LOG"},
                {"step": 5, "key": "SEND_FIRE_ALERT_AND_LOG", "name": "Send Fire Alert and Log Fire", "actions": ["PUSH_ALERT", "LOG_EVENT"], "alertType": "FIRE_DETECTED", "next": "CHECK_NEXT_ZONE"},
                {"step": 6, "key": "DETECT_UNKNOWN_PERSON", "name": "Detect Unknown Person", "action": "ANALYZE_VISION", "mode": "PERSON_DETECTION", "onTrue": "CAPTURE_INTRUDER_SNAPSHOT", "onFalse": "CHECK_NEXT_ZONE"},
                {"step": 7, "key": "CAPTURE_INTRUDER_SNAPSHOT", "name": "Capture Snapshot", "action": "CAPTURE_MEDIA", "mode": "SNAPSHOT", "next": "PUSH_INTRUSION_WARNING"},
                {"step": 8, "key": "PUSH_INTRUSION_WARNING", "name": "Push Warning", "action": "PUSH_ALERT", "alertType": "INTRUDER_WARNING", "next": "LOG_INTRUSION"},
                {"step": 9, "key": "LOG_INTRUSION", "name": "Log Intrusion", "action": "LOG_EVENT", "eventType": "INTRUSION_DETECTED", "next": "CHECK_NEXT_ZONE"},
                {"step": 10, "key": "CHECK_NEXT_ZONE", "name": "Check Next Zone", "action": "CHECK_IF", "onTrue": "NAVIGATE_TO_ZONE", "onFalse": "RETURN_HOME"},
                {"step": 11, "key": "ALL_ZONES_DONE", "name": "All Zones Done", "action": "CHECK_IF", "condition": "remainingZones == 0", "onTrue": "RETURN_HOME"},
                {"step": 12, "key": "RETURN_HOME", "name": "Auto Return to Home Point", "action": "DOCK", "next": "MISSION_COMPLETED"},
                {"step": 13, "key": "MISSION_COMPLETED", "name": "Mission Completed", "action": "LOG_EVENT", "eventType": "NIGHT_PATROL_COMPLETED", "terminal": true}
              ],
              "parameters": {
                "patrolZone": "ZONE_KEY",
                "homePoint": "ENDPOINT_KEY"
              },
              "tasks": [
                {
                  "task": {
                    "name": "Night silent patrol",
                    "taskType": "NIGHT_PATROL",
                    "description": "Tuần tra các zone vào ban đêm mà không phát âm thanh.",
                    "required": true,
                    "status": "ENABLED"
                  },
                  "steps": [
                    {
                      "name": "Start night patrol",
                      "stepType": "NOTIFY",
                      "action": "LOG_EVENT",
                      "description": "Ghi nhận bắt đầu night silent patrol.",
                      "timeoutSeconds": 10,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "eventType": "NIGHT_PATROL_STARTED", "severity": "INFO", "description": "Night silent patrol started."},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Navigate to zone",
                      "stepType": "NAVIGATE",
                      "action": "PATROL_ZONE",
                      "description": "Di chuyển tới zone hiện tại.",
                      "timeoutSeconds": 900,
                      "retryCount": 1,
                      "retryDelaySeconds": 5,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "zoneKey": {"$parameter": "patrolZone"}, "pathPattern": "ZIGZAG", "coverageRequired": 100},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Check temperature or smoke",
                      "stepType": "SENSE_AND_DETECT",
                      "action": "READ_ENVIRONMENT",
                      "description": "Kiểm tra nhiệt độ và khói, không kích hoạt âm thanh.",
                      "timeoutSeconds": 120,
                      "retryCount": 2,
                      "retryDelaySeconds": 5,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "sensors": ["TEMPERATURE", "SMOKE"], "durationSeconds": 10, "sampleIntervalMs": 500},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Check fire hazard",
                      "stepType": "CONDITION",
                      "action": "CHECK_IF",
                      "description": "Nếu có fire hazard thì ghi video và gửi alert; nếu không thì kiểm tra người lạ.",
                      "timeoutSeconds": 10,
                      "retryCount": 0,
                      "retryDelaySeconds": 0,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "leftOperand": "fireHazardDetected", "operator": "EQ", "rightOperand": true, "onTrue": "Capture fire video", "onFalse": "Detect unknown person"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Capture fire video",
                      "stepType": "EXECUTE_ACTION",
                      "action": "CAPTURE_MEDIA",
                      "description": "Ghi video bằng chứng fire hazard.",
                      "timeoutSeconds": 120,
                      "retryCount": 2,
                      "retryDelaySeconds": 5,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "VIDEO", "durationSeconds": 30, "storageRequired": true},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Send fire alert and log fire",
                      "stepType": "NOTIFY",
                      "action": "PUSH_ALERT",
                      "description": "Gửi fire alert; event log sẽ ghi nhận kèm evidence reference.",
                      "timeoutSeconds": 30,
                      "retryCount": 3,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "alertType": "FIRE_DETECTED", "severity": "CRITICAL", "message": "Phát hiện fire hazard trong night silent patrol.", "recipientScope": "HOUSE_MEMBERS"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Detect unknown person",
                      "stepType": "SENSE_AND_DETECT",
                      "action": "ANALYZE_VISION",
                      "description": "Kiểm tra người lạ mà không phát âm thanh.",
                      "timeoutSeconds": 180,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "PERSON_DETECTION"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Capture intruder snapshot",
                      "stepType": "EXECUTE_ACTION",
                      "action": "CAPTURE_MEDIA",
                      "description": "Chụp snapshot người lạ.",
                      "timeoutSeconds": 60,
                      "retryCount": 2,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "SNAPSHOT", "storageRequired": true},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Push intrusion warning",
                      "stepType": "NOTIFY",
                      "action": "PUSH_ALERT",
                      "description": "Gửi warning notification, không kích hoạt còi.",
                      "timeoutSeconds": 30,
                      "retryCount": 3,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "alertType": "INTRUDER_WARNING", "severity": "HIGH", "message": "Phát hiện người lạ trong night silent patrol.", "recipientScope": "HOUSE_MEMBERS"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Log intrusion",
                      "stepType": "NOTIFY",
                      "action": "LOG_EVENT",
                      "description": "Ghi intrusion event và chuyển sang zone tiếp theo.",
                      "timeoutSeconds": 30,
                      "retryCount": 2,
                      "retryDelaySeconds": 5,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "eventType": "INTRUSION_DETECTED", "severity": "HIGH", "description": "Intrusion evidence and warning were recorded."},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Check next zone",
                      "stepType": "CONDITION",
                      "action": "CHECK_IF",
                      "description": "Nếu còn zone thì quay lại Navigate to Zone; nếu hết thì về home point.",
                      "timeoutSeconds": 10,
                      "retryCount": 0,
                      "retryDelaySeconds": 0,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "leftOperand": "remainingZones", "operator": "GT", "rightOperand": 0, "onTrue": "Navigate to zone", "onFalse": "Auto return to home point"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Auto return to home point",
                      "stepType": "NAVIGATE",
                      "action": "DOCK",
                      "description": "Quay về home point/trạm sạc.",
                      "timeoutSeconds": 900,
                      "retryCount": 2,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "dockEndpointKey": {"$parameter": "homePoint"}},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Mission completed",
                      "stepType": "NOTIFY",
                      "action": "LOG_EVENT",
                      "description": "Đánh dấu night silent patrol hoàn tất.",
                      "timeoutSeconds": 10,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "eventType": "NIGHT_PATROL_COMPLETED", "severity": "INFO", "description": "Night silent patrol completed after returning home."},
                      "inputContract": {},
                      "outputMapping": {}
                    }
                  ]
                }
              ]
            }'::jsonb,
            now()
        );
    END IF;
END $$;

-- Flow 4: Fire hazard interrupt response.
DO $$
DECLARE
    definition_id_value bigint;
BEGIN
    INSERT INTO workflow_definition(definition_key, name, created_at)
    VALUES ('core-fire-hazard-interrupt-response',
            'Flow 4 - Fire Hazard Interrupt Response',
            now())
    ON CONFLICT (definition_key) DO UPDATE
        SET name = EXCLUDED.name
    RETURNING definition_id INTO definition_id_value;

    IF definition_id_value IS NULL THEN
        SELECT definition_id INTO definition_id_value
        FROM workflow_definition
        WHERE definition_key = 'core-fire-hazard-interrupt-response';
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM workflow_version
        WHERE definition_id = definition_id_value AND version_no = 1
    ) THEN
        INSERT INTO workflow_version(
            definition_id, version_no, status, definition_document, created_at
        ) VALUES (
            definition_id_value,
            1,
            'DRAFT',
            '{
              "workflow": {
                "name": "Flow 4 - Fire Hazard Interrupt Response",
                "description": "Ưu tiên xử lý tín hiệu cháy, thu bằng chứng, cảnh báo thành viên House và ghi nhận event.",
                "workflowType": "FIRE_HAZARD_INTERRUPT",
                "template": true,
                "variableContract": {}
              },
              "interruptPolicy": {
                "priority": "CRITICAL",
                "preemptCurrentTask": true,
                "resumeInterruptedTask": "RECONCILING",
                "idempotencyScope": "ROBOT_AND_INTERRUPT_EVENT"
              },
              "businessFlow": [
                {"step": 1, "key": "INTERRUPT_TRIGGER", "name": "Interrupt Trigger", "action": "RECEIVE_COMMAND", "inputType": "TEXT", "priority": "CRITICAL", "next": "CAPTURE_FIRE_EVIDENCE"},
                {"step": 2, "key": "CAPTURE_FIRE_EVIDENCE", "name": "Capture Image or Video", "action": "CAPTURE_MEDIA", "allowedModes": ["SNAPSHOT", "VIDEO"], "next": "SOUND_FIRE_ALARM"},
                {"step": 3, "key": "SOUND_FIRE_ALARM", "name": "Sound Alarm", "action": "PLAY_AUDIO", "mode": "SIREN", "next": "SEND_FIRE_ALERT"},
                {"step": 4, "key": "SEND_FIRE_ALERT", "name": "Send Fire Alert", "action": "PUSH_ALERT", "alertType": "FIRE_DETECTED", "recipientScope": "HOUSE_MEMBERS", "next": "LOG_FIRE_EVENT"},
                {"step": 5, "key": "LOG_FIRE_EVENT", "name": "Log Event", "action": "LOG_EVENT", "eventType": "FIRE_HAZARD_INTERRUPT", "stores": ["occurredAt", "evidenceReferences", "alertStatus"], "terminal": true}
              ],
              "parameters": {},
              "tasks": [
                {
                  "task": {
                    "name": "Fire hazard interrupt response",
                    "taskType": "INTERRUPT_RESPONSE",
                    "description": "Xử lý fire interrupt ở mức ưu tiên CRITICAL.",
                    "required": true,
                    "status": "ENABLED"
                  },
                  "steps": [
                    {
                      "name": "Receive fire interrupt",
                      "stepType": "COMMUNICATE",
                      "action": "RECEIVE_COMMAND",
                      "description": "Nhận tín hiệu fire hazard từ robot hoặc gateway.",
                      "timeoutSeconds": 30,
                      "retryCount": 0,
                      "retryDelaySeconds": 0,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "inputType": "TEXT", "priority": "CRITICAL"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Capture fire evidence",
                      "stepType": "EXECUTE_ACTION",
                      "action": "CAPTURE_MEDIA",
                      "description": "Thu image/video bằng chứng fire hazard.",
                      "timeoutSeconds": 120,
                      "retryCount": 2,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "SNAPSHOT", "allowedModes": ["SNAPSHOT", "VIDEO"], "storageRequired": true},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Sound fire alarm",
                      "stepType": "EXECUTE_ACTION",
                      "action": "PLAY_AUDIO",
                      "description": "Phát còi cảnh báo cháy.",
                      "timeoutSeconds": 30,
                      "retryCount": 2,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "SIREN"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Send fire alert",
                      "stepType": "NOTIFY",
                      "action": "PUSH_ALERT",
                      "description": "Gửi cảnh báo cháy cho backend và thành viên House phù hợp.",
                      "timeoutSeconds": 30,
                      "retryCount": 3,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "alertType": "FIRE_DETECTED", "severity": "CRITICAL", "message": "Robot phát hiện fire hazard và đã kích hoạt interrupt response.", "recipientScope": "HOUSE_MEMBERS"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Log fire hazard event",
                      "stepType": "NOTIFY",
                      "action": "LOG_EVENT",
                      "description": "Ghi timestamp, evidence references và alert status của fire hazard.",
                      "timeoutSeconds": 30,
                      "retryCount": 3,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "eventType": "FIRE_HAZARD_INTERRUPT", "severity": "CRITICAL", "description": "Fire interrupt evidence and alert delivery recorded."},
                      "inputContract": {},
                      "outputMapping": {}
                    }
                  ]
                }
              ]
            }'::jsonb,
            now()
        );
    END IF;
END $$;

-- Flow 3: On-demand remote inspection.
DO $$
DECLARE
    definition_id_value bigint;
BEGIN
    INSERT INTO workflow_definition(definition_key, name, created_at)
    VALUES ('core-on-demand-remote-inspection',
            'Flow 3 - On-Demand Remote Inspection',
            now())
    ON CONFLICT (definition_key) DO UPDATE
        SET name = EXCLUDED.name
    RETURNING definition_id INTO definition_id_value;

    IF definition_id_value IS NULL THEN
        SELECT definition_id INTO definition_id_value
        FROM workflow_definition
        WHERE definition_key = 'core-on-demand-remote-inspection';
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM workflow_version
        WHERE definition_id = definition_id_value AND version_no = 1
    ) THEN
        INSERT INTO workflow_version(
            definition_id, version_no, status, definition_document, created_at
        ) VALUES (
            definition_id_value,
            1,
            'DRAFT',
            '{
              "workflow": {
                "name": "Flow 3 - On-Demand Remote Inspection",
                "description": "Thực hiện kiểm tra từ xa theo yêu cầu, stream video, đo nhiệt độ/khói và quay về trạm sạc.",
                "workflowType": "ON_DEMAND_REMOTE_INSPECTION",
                "template": true,
                "variableContract": {}
              },
              "businessFlow": [
                {"step": 1, "key": "USER_SENDS_REQUEST", "name": "User Sends Request", "action": "RECEIVE_COMMAND", "inputType": "TEXT", "next": "ROBOT_RECEIVES_REQUEST"},
                {"step": 2, "key": "ROBOT_RECEIVES_REQUEST", "name": "Robot Receives Request", "action": "RECEIVE_COMMAND", "inputType": "TEXT", "next": "NAVIGATE_TO_TARGET_AREA"},
                {"step": 3, "key": "NAVIGATE_TO_TARGET_AREA", "name": "Navigate to Target Area", "action": "MOVE_TO_POINT", "next": "STREAM_LIVE_VIDEO"},
                {"step": 4, "key": "STREAM_LIVE_VIDEO", "name": "Stream Live Video", "action": "CAPTURE_MEDIA", "mode": "STREAM", "next": "MEASURE_TEMPERATURE_AND_SMOKE"},
                {"step": 5, "key": "MEASURE_TEMPERATURE_AND_SMOKE", "name": "Measure Temperature and Detect Smoke", "action": "READ_ENVIRONMENT", "sensors": ["TEMPERATURE", "SMOKE"], "next": "SEND_INSPECTION_RESULTS"},
                {"step": 6, "key": "SEND_INSPECTION_RESULTS", "name": "Send Inspection Results", "action": "LOG_EVENT", "eventType": "REMOTE_INSPECTION_RESULT", "next": "RETURN_TO_CHARGING_STATION"},
                {"step": 7, "key": "RETURN_TO_CHARGING_STATION", "name": "Auto Return to Charging Station", "action": "DOCK", "next": "MISSION_COMPLETED"},
                {"step": 8, "key": "MISSION_COMPLETED", "name": "Mission Completed", "action": "LOG_EVENT", "eventType": "REMOTE_INSPECTION_COMPLETED", "terminal": true}
              ],
              "parameters": {
                "targetArea": "ENDPOINT_KEY",
                "homePoint": "ENDPOINT_KEY"
              },
              "tasks": [
                {
                  "task": {
                    "name": "Remote inspection",
                    "taskType": "REMOTE_INSPECTION",
                    "description": "Kiểm tra khu vực theo request của người dùng.",
                    "required": true,
                    "status": "ENABLED"
                  },
                  "steps": [
                    {
                      "name": "Receive inspection request",
                      "stepType": "COMMUNICATE",
                      "action": "RECEIVE_COMMAND",
                      "description": "Robot nhận request kiểm tra từ backend.",
                      "timeoutSeconds": 60,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "inputType": "TEXT"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Navigate to target area",
                      "stepType": "NAVIGATE",
                      "action": "MOVE_TO_POINT",
                      "description": "Di chuyển tới khu vực được yêu cầu kiểm tra.",
                      "timeoutSeconds": 900,
                      "retryCount": 2,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "endpointKey": {"$parameter": "targetArea"}},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Stream live video",
                      "stepType": "EXECUTE_ACTION",
                      "action": "CAPTURE_MEDIA",
                      "description": "Mở stream video để người dùng quan sát từ xa.",
                      "timeoutSeconds": 3600,
                      "retryCount": 1,
                      "retryDelaySeconds": 5,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "STREAM", "storageRequired": false},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Measure temperature and smoke",
                      "stepType": "SENSE_AND_DETECT",
                      "action": "READ_ENVIRONMENT",
                      "description": "Đo nhiệt độ và kiểm tra khói tại khu vực.",
                      "timeoutSeconds": 120,
                      "retryCount": 2,
                      "retryDelaySeconds": 5,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "sensors": ["TEMPERATURE", "SMOKE"], "durationSeconds": 10, "sampleIntervalMs": 500},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Send inspection results",
                      "stepType": "NOTIFY",
                      "action": "LOG_EVENT",
                      "description": "Lưu và gửi kết quả nhiệt độ/khói về backend và người dùng.",
                      "timeoutSeconds": 30,
                      "retryCount": 3,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "eventType": "REMOTE_INSPECTION_RESULT", "severity": "INFO", "description": "Inspection result contains temperature and smoke readings."},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Auto return to charging station",
                      "stepType": "NAVIGATE",
                      "action": "DOCK",
                      "description": "Robot quay về home point/trạm sạc đã cấu hình.",
                      "timeoutSeconds": 900,
                      "retryCount": 2,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "dockEndpointKey": {"$parameter": "homePoint"}},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Mission completed",
                      "stepType": "NOTIFY",
                      "action": "LOG_EVENT",
                      "description": "Đánh dấu mission hoàn tất sau khi robot về trạm sạc.",
                      "timeoutSeconds": 10,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "eventType": "REMOTE_INSPECTION_COMPLETED", "severity": "INFO", "description": "Remote inspection completed after return to charging station."},
                      "inputContract": {},
                      "outputMapping": {}
                    }
                  ]
                }
              ]
            }'::jsonb,
            now()
        );
    END IF;
END $$;

-- Flow 2: Away Mode intrusion monitoring.
DO $$
DECLARE
    definition_id_value bigint;
BEGIN
    INSERT INTO workflow_definition(definition_key, name, created_at)
    VALUES ('core-away-mode-intrusion-monitoring',
            'Flow 2 - Away Mode Intrusion Monitoring',
            now())
    ON CONFLICT (definition_key) DO UPDATE
        SET name = EXCLUDED.name
    RETURNING definition_id INTO definition_id_value;

    IF definition_id_value IS NULL THEN
        SELECT definition_id INTO definition_id_value
        FROM workflow_definition
        WHERE definition_key = 'core-away-mode-intrusion-monitoring';
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM workflow_version
        WHERE definition_id = definition_id_value AND version_no = 1
    ) THEN
        INSERT INTO workflow_version(
            definition_id, version_no, status, definition_document, created_at
        ) VALUES (
            definition_id_value,
            1,
            'DRAFT',
            '{
              "workflow": {
                "name": "Flow 2 - Away Mode Intrusion Monitoring",
                "description": "Giám sát xâm nhập trong Away Mode, bỏ qua thành viên House, quay về home point sau khi hoàn tất các zone.",
                "workflowType": "AWAY_MODE_INTRUSION_MONITORING",
                "template": true,
                "variableContract": {}
              },
              "businessFlow": [
                {"step": 1, "key": "START_AWAY_MONITORING", "name": "Start Patrol", "action": "LOG_EVENT", "eventType": "AWAY_MODE_PATROL_STARTED", "next": "NAVIGATE_TO_ZONE"},
                {"step": 2, "key": "NAVIGATE_TO_ZONE", "name": "Navigate to Zone", "action": "PATROL_ZONE", "next": "MONITOR_INTRUSION"},
                {"step": 3, "key": "MONITOR_INTRUSION", "name": "Monitor Intrusion", "action": "ANALYZE_VISION", "mode": "PERSON_DETECTION", "next": "INTRUSION_DETECTED"},
                {"step": 4, "key": "INTRUSION_DETECTED", "name": "Intrusion Detected?", "action": "CHECK_IF", "onTrue": "CHECK_MEMBERSHIP", "onFalse": "CHECK_NEXT_ZONE"},
                {"step": 5, "key": "CHECK_MEMBERSHIP", "name": "Check Membership", "action": "CHECK_IF", "onTrue": "CHECK_NEXT_ZONE", "onFalse": "CAPTURE_INTRUDER_EVIDENCE"},
                {"step": 6, "key": "CAPTURE_INTRUDER_EVIDENCE", "name": "Capture Evidence", "action": "CAPTURE_MEDIA", "next": "SOUND_INTRUDER_ALARM"},
                {"step": 7, "key": "SOUND_INTRUDER_ALARM", "name": "Sound Alarm", "action": "PLAY_AUDIO", "next": "SEND_INTRUDER_ALERT"},
                {"step": 8, "key": "SEND_INTRUDER_ALERT", "name": "Send Intruder Alert", "action": "PUSH_ALERT", "next": "CHECK_NEXT_ZONE"},
                {"step": 9, "key": "CHECK_NEXT_ZONE", "name": "Check Next Zone", "action": "CHECK_IF", "onTrue": "NAVIGATE_TO_ZONE", "onFalse": "ALL_ZONES_COMPLETED"},
                {"step": 10, "key": "REPEAT_MONITORING", "name": "Repeat Monitoring", "action": "LOOP", "when": "remainingZones > 0", "target": "NAVIGATE_TO_ZONE"},
                {"step": 11, "key": "ALL_ZONES_COMPLETED", "name": "All Zones Completed", "action": "LOG_EVENT", "eventType": "ALL_ZONES_MONITORED", "next": "CONTINUE_PATROL"},
                {"step": 12, "key": "CONTINUE_PATROL", "name": "Continue Patrol", "action": "LOG_EVENT", "eventType": "AWAY_MODE_PATROL_CONTINUED", "next": "RETURN_HOME"},
                {"step": 13, "key": "RETURN_HOME", "name": "Auto Return to Home Point", "action": "DOCK", "next": "MISSION_COMPLETED"},
                {"step": 14, "key": "MISSION_COMPLETED", "name": "Mission Completed", "action": "LOG_EVENT", "eventType": "AWAY_MODE_MISSION_COMPLETED", "terminal": true}
              ],
              "parameters": {
                "patrolZone": "ZONE_KEY",
                "homePoint": "ENDPOINT_KEY"
              },
              "tasks": [
                {
                  "task": {
                    "name": "Away Mode intrusion monitoring",
                    "taskType": "AWAY_MODE_PATROL",
                    "description": "Giám sát intrusion theo từng zone và tự động quay về home point.",
                    "required": true,
                    "status": "ENABLED"
                  },
                  "steps": [
                    {
                      "name": "Start Away Mode monitoring",
                      "stepType": "NOTIFY",
                      "action": "LOG_EVENT",
                      "description": "Bắt đầu nhiệm vụ giám sát Away Mode.",
                      "timeoutSeconds": 10,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "eventType": "AWAY_MODE_PATROL_STARTED", "severity": "INFO", "description": "Away Mode intrusion monitoring started."},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Navigate to zone",
                      "stepType": "NAVIGATE",
                      "action": "PATROL_ZONE",
                      "description": "Di chuyển tới zone hiện tại.",
                      "timeoutSeconds": 900,
                      "retryCount": 1,
                      "retryDelaySeconds": 5,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "zoneKey": {"$parameter": "patrolZone"}, "pathPattern": "ZIGZAG", "coverageRequired": 100},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Monitor intrusion",
                      "stepType": "SENSE_AND_DETECT",
                      "action": "ANALYZE_VISION",
                      "description": "Theo dõi người có khả năng xâm nhập.",
                      "timeoutSeconds": 300,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "PERSON_DETECTION"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Check intrusion",
                      "stepType": "CONDITION",
                      "action": "CHECK_IF",
                      "description": "Xác định có intrusion hay không.",
                      "timeoutSeconds": 10,
                      "retryCount": 0,
                      "retryDelaySeconds": 0,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "leftOperand": "intrusionDetected", "operator": "EQ", "rightOperand": true, "onTrue": "Check membership", "onFalse": "Check next zone"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Check membership",
                      "stepType": "CONDITION",
                      "action": "CHECK_IF",
                      "description": "Kiểm tra người được phát hiện có phải thành viên House hay không.",
                      "timeoutSeconds": 10,
                      "retryCount": 0,
                      "retryDelaySeconds": 0,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "leftOperand": "isHouseMember", "operator": "EQ", "rightOperand": true, "onTrue": "Check next zone", "onFalse": "Capture intruder evidence"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Capture intruder evidence",
                      "stepType": "EXECUTE_ACTION",
                      "action": "CAPTURE_MEDIA",
                      "description": "Chụp bằng chứng người không phải thành viên.",
                      "timeoutSeconds": 60,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "SNAPSHOT", "storageRequired": true},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Sound intruder alarm",
                      "stepType": "EXECUTE_ACTION",
                      "action": "PLAY_AUDIO",
                      "description": "Phát còi cảnh báo xâm nhập.",
                      "timeoutSeconds": 30,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "mode": "SIREN"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Send intruder alert",
                      "stepType": "NOTIFY",
                      "action": "PUSH_ALERT",
                      "description": "Gửi cảnh báo người lạ tới thành viên House.",
                      "timeoutSeconds": 30,
                      "retryCount": 3,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "alertType": "INTRUDER_DETECTED", "severity": "HIGH", "message": "Robot phát hiện người không phải thành viên trong Away Mode."},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Check next zone",
                      "stepType": "CONDITION",
                      "action": "CHECK_IF",
                      "description": "Kiểm tra còn zone chưa giám sát hay không.",
                      "timeoutSeconds": 10,
                      "retryCount": 0,
                      "retryDelaySeconds": 0,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "leftOperand": "remainingZones", "operator": "GT", "rightOperand": 0, "onTrue": "Navigate to zone", "onFalse": "All zones completed"},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "All zones completed",
                      "stepType": "NOTIFY",
                      "action": "LOG_EVENT",
                      "description": "Ghi nhận đã giám sát xong mọi zone.",
                      "timeoutSeconds": 10,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "eventType": "ALL_ZONES_MONITORED", "severity": "INFO", "description": "All Away Mode zones have been monitored."},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Continue patrol",
                      "stepType": "NOTIFY",
                      "action": "LOG_EVENT",
                      "description": "Tiếp tục workflow sau khi hoàn tất kiểm tra zone.",
                      "timeoutSeconds": 10,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "eventType": "AWAY_MODE_PATROL_CONTINUED", "severity": "INFO", "description": "Away Mode patrol continues after zone checks."},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Auto return to home point",
                      "stepType": "NAVIGATE",
                      "action": "DOCK",
                      "description": "Robot quay về home point đã cấu hình.",
                      "timeoutSeconds": 900,
                      "retryCount": 2,
                      "retryDelaySeconds": 10,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "dockEndpointKey": {"$parameter": "homePoint"}},
                      "inputContract": {},
                      "outputMapping": {}
                    },
                    {
                      "name": "Mission completed",
                      "stepType": "NOTIFY",
                      "action": "LOG_EVENT",
                      "description": "Đánh dấu mission Away Mode đã hoàn tất.",
                      "timeoutSeconds": 10,
                      "retryCount": 1,
                      "retryDelaySeconds": 3,
                      "status": "ENABLED",
                      "staticConfig": {"schemaVersion": 1, "eventType": "AWAY_MODE_MISSION_COMPLETED", "severity": "INFO", "description": "Away Mode intrusion monitoring mission completed."},
                      "inputContract": {},
                      "outputMapping": {}
                    }
                  ]
                }
              ]
            }'::jsonb,
            now()
        );
    END IF;
END $$;
