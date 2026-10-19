package com.hsmibot.workflow.entity;
import jakarta.persistence.*; import lombok.*; import java.time.LocalDateTime;
@Entity @Table(name="workflow_run_context") @Getter @Setter @NoArgsConstructor
public class WorkflowRunContext {
 @Id @GeneratedValue(strategy=GenerationType.IDENTITY) @Column(name="context_id") private Long contextId;
 @OneToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="run_id",unique=true) private WorkflowRun workflowRun;
 @Column(name="context_json",nullable=false,columnDefinition="text") private String contextJson="{}";
 @Column(name="current_step_id") private Long currentStepId;
 @Column(nullable=false) private long version;
 @Column(name="updated_at",nullable=false) private LocalDateTime updatedAt;
}
