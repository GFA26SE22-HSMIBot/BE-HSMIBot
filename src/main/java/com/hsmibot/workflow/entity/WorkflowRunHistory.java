package com.hsmibot.workflow.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity @Table(name="workflow_run_history") @Getter @Setter @NoArgsConstructor
public class WorkflowRunHistory {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) @Column(name="history_id") private Long historyId;
    @Column(name="workflow_run_id",nullable=false) private Long workflowRunId;
    @Column(name="task_run_id") private Long taskRunId;
    @Column(name="step_run_id") private Long stepRunId;
    @Column(name="house_id",nullable=false) private Long houseId;
    @Column(name="event_type",nullable=false) private String eventType;
    @Column(name="from_status") private String fromStatus;
    @Column(name="to_status") private String toStatus;
    @Column(columnDefinition="text") private String payload;
    @Column(name="occurred_at",nullable=false) private LocalDateTime occurredAt;
}
