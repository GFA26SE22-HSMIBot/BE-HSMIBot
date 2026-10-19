package com.hsmibot.workflow.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity @Table(name="workflow_event_outbox") @Getter @Setter @NoArgsConstructor
public class WorkflowEventOutbox {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) @Column(name="outbox_id") private Long outboxId;
    @Column(name="house_id",nullable=false) private Long houseId;
    @Column(name="workflow_run_id",nullable=false) private Long workflowRunId;
    @Column(name="event_type",nullable=false) private String eventType;
    @Column(columnDefinition="text",nullable=false) private String payload;
    @Column(nullable=false) private String status;
    @Column(nullable=false) private int attempts;
    @Column(name="created_at",nullable=false) private LocalDateTime createdAt;
    @Column(name="published_at") private LocalDateTime publishedAt;
}
