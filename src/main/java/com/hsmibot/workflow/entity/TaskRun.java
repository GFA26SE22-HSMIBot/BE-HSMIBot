package com.hsmibot.workflow.entity;
import com.hsmibot.common.entity.AuditableEntity; import jakarta.persistence.*; import lombok.*; import java.time.LocalDateTime;
@Entity @Table(name="task_run") @Getter @Setter @NoArgsConstructor
public class TaskRun extends AuditableEntity { @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long taskRunId; @ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="workflow_run_id") WorkflowRun workflowRun; @ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="workflow_task_id") WorkflowTask workflowTask; @Column(name="sequence_no") Integer sequenceNo; String status; @Column(name="started_at") LocalDateTime startedAt; @Column(name="completed_at") LocalDateTime completedAt; @Column(name="error_message",columnDefinition="text") String errorMessage; }
