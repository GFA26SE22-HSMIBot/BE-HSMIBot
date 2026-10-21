package com.hsmibot.schedule.entity;
import jakarta.persistence.*; import lombok.*; import java.time.LocalDateTime;
@Getter @Setter @NoArgsConstructor @Entity @Table(name="schedule_execution",uniqueConstraints=@UniqueConstraint(name="uq_schedule_occurrence",columnNames={"schedule_id","scheduled_at"}))
public class ScheduleExecution {
 @Id @GeneratedValue(strategy=GenerationType.IDENTITY) @Column(name="execution_id") private Long executionId;
 @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="schedule_id",nullable=false) private Schedule schedule;
 @Column(name="scheduled_at",nullable=false) private LocalDateTime scheduledAt; @Column(name="workflow_run_id") private Long workflowRunId;
 @Column(name="idempotency_key",nullable=false,unique=true) private String idempotencyKey; @Column(nullable=false) private String status; @Column(nullable=false) private int attempt;
 @Column(name="error_message",columnDefinition="text") private String errorMessage; @Column(name="created_at",nullable=false) private LocalDateTime createdAt; @Column(name="completed_at") private LocalDateTime completedAt;
}
