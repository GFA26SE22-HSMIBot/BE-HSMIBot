package com.hsmibot.mission.entity;

import com.hsmibot.account.entity.Account;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.schedule.entity.Schedule;
import com.hsmibot.workflow.entity.Workflow;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "mission")
public class Mission {

    @Column(name="cancel_requested_at") private LocalDateTime cancelRequestedAt;
    @Column(name="context_json",columnDefinition="text") private String contextJson="{}";
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "mission_id")
    private Long missionId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "robot_id")
    private Robot robot;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "requested_by")
    private Account requestedBy;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "workflow_id")
    private Workflow workflow;


    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @Column(name="execution_snapshot",columnDefinition="jsonb") private java.util.Map<String,Object> executionSnapshot;

    /** Mission Route Plan frozen at start (V65); null for Missions without navigation or started before V65. */
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @Column(name="route_plan",columnDefinition="jsonb") private java.util.Map<String,Object> routePlan;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "schedule_id")
    private Schedule schedule;

    @Column(name = "mission_name")
    private String missionName;

    @Column(name = "mission_type")
    private String missionType;

    @Column(name = "priority")
    private Integer priority;

    @Column(name = "status")
    private String status;

    @Column(name = "trigger_type")
    private String triggerType;

    @Column(name = "start_position_x")
    private BigDecimal startPositionX;

    @Column(name = "start_position_y")
    private BigDecimal startPositionY;

    @Column(name = "target_position_x")
    private BigDecimal targetPositionX;

    @Column(name = "target_position_y")
    private BigDecimal targetPositionY;

    @Column(name = "error_message", columnDefinition = "text")
    private String errorMessage;

    @Column(name = "started_at")
    private LocalDateTime startedAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    @Column(name = "cancelled_at")
    private LocalDateTime cancelledAt;


    @Column(name="request_key",length=128) private String requestKey;
    @Column(name="request_fingerprint",length=64) private String requestFingerprint;

    @Column(name = "created_at")
    private LocalDateTime createdAt;
}
