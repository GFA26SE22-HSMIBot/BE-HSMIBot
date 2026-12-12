-- Per-member functional permissions across 7 capabilities (Giám sát: LIVE_VIEW/HISTORY/MEDIA,
-- Điều khiển: TELEOP/MISSION_RUN/ROBOT_COMMAND, Quản trị nhẹ: WORKFLOW_MANAGE).
CREATE TABLE house_member_permission (
    house_member_id BIGINT PRIMARY KEY,
    house_id BIGINT NOT NULL REFERENCES house(house_id),
    live_view_enabled BOOLEAN NOT NULL DEFAULT false,
    history_enabled BOOLEAN NOT NULL DEFAULT false,
    media_enabled BOOLEAN NOT NULL DEFAULT false,
    teleop_enabled BOOLEAN NOT NULL DEFAULT false,
    mission_run_enabled BOOLEAN NOT NULL DEFAULT false,
    robot_command_enabled BOOLEAN NOT NULL DEFAULT false,
    workflow_manage_enabled BOOLEAN NOT NULL DEFAULT false,
    revision BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMP(6) WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_by_account_id BIGINT REFERENCES account(account_id),
    CONSTRAINT fk_member_perm_house_member
        FOREIGN KEY (house_id, house_member_id)
        REFERENCES house_member(house_id, house_member_id)
        ON DELETE CASCADE
);

CREATE INDEX ix_house_member_permission_house
    ON house_member_permission(house_id);

-- Backfill existing ACTIVE MEMBER rows with the house's existing 3 read defaults so current houses
-- preserve their configured camera/history/media access while leaving new control/manage flags false.
INSERT INTO house_member_permission (
    house_member_id,
    house_id,
    live_view_enabled,
    history_enabled,
    media_enabled,
    teleop_enabled,
    mission_run_enabled,
    robot_command_enabled,
    workflow_manage_enabled,
    revision
)
SELECT
    hm.house_member_id,
    hm.house_id,
    COALESCE(hap.member_live_view_enabled, false),
    COALESCE(hap.member_history_enabled, false),
    COALESCE(hap.member_media_enabled, false),
    false,
    false,
    false,
    false,
    0
FROM house_member hm
LEFT JOIN house_access_policy hap ON hap.house_id = hm.house_id
WHERE hm.status = 'ACTIVE'
  AND hm.role = 'MEMBER'
ON CONFLICT (house_member_id) DO NOTHING;
