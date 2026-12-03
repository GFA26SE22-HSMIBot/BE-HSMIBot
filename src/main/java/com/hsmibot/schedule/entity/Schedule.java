package com.hsmibot.schedule.entity;

import com.hsmibot.common.entity.AuditableEntity;
import com.hsmibot.house.entity.House;
import com.hsmibot.workflow.entity.Workflow;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "schedule")
public class Schedule extends AuditableEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name="schedule_id") private Long scheduleId;
    @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="house_id",nullable=false) private House house;
    @ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="workflow_id") private Workflow workflow;

    @Column(name="created_by_account_id",nullable=false) private Long createdByAccountId;
    @Column(name="schedule_name",nullable=false) private String scheduleName;
    @Column(name="description",columnDefinition="text") private String description;
    @Column(name="schedule_type",nullable=false) private String scheduleType;
    @Column(name="robot_selection",nullable=false) private String robotSelection;
    @Column(name="robot_id") private Long robotId;
    @Column(name="cron_expression") private String cronExpression;
    @Column(name="timezone",nullable=false) private String timezone;
    // Persist UTC wall times directly into timestamp-without-time-zone columns.
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME) @Column(name="start_at") private LocalDateTime startAt;
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME) @Column(name="end_at") private LocalDateTime endAt;
    @Column(name="repeat_interval") private Integer repeatInterval;
    @Column(name="enabled",nullable=false) private Boolean enabled;
    @Column(name="status",nullable=false) private String status;
    @Column(name="misfire_policy",nullable=false) private String misfirePolicy;
    @Column(name="max_retries",nullable=false) private Integer maxRetries;
    @Column(name="retry_count",nullable=false) private Integer retryCount;
    @Column(name="busy_delay_seconds",nullable=false) private int busyDelaySeconds;
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME) @Column(name="next_run_at") private LocalDateTime nextRunAt;
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME) @Column(name="last_run_at") private LocalDateTime lastRunAt;
    @Column(name="last_error",columnDefinition="text") private String lastError;
}
