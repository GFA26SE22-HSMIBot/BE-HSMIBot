package com.hsmibot.house.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "house_member_permission")
public class HouseMemberPermission {

    @Id
    @Column(name = "house_member_id")
    private Long houseMemberId;

    @Column(name = "house_id", nullable = false)
    private Long houseId;

    @Column(name = "live_view_enabled", nullable = false)
    private boolean liveViewEnabled;

    @Column(name = "history_enabled", nullable = false)
    private boolean historyEnabled;

    @Column(name = "media_enabled", nullable = false)
    private boolean mediaEnabled;

    @Column(name = "teleop_enabled", nullable = false)
    private boolean teleopEnabled;

    @Column(name = "mission_run_enabled", nullable = false)
    private boolean missionRunEnabled;

    @Column(name = "robot_command_enabled", nullable = false)
    private boolean robotCommandEnabled;

    @Column(name = "workflow_manage_enabled", nullable = false)
    private boolean workflowManageEnabled;

    @Version
    @Column(name = "revision", nullable = false)
    private long revision;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    @Column(name = "updated_by_account_id")
    private Long updatedByAccountId;
}
