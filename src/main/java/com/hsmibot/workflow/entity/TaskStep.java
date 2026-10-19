package com.hsmibot.workflow.entity;

import com.hsmibot.common.entity.AuditableEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.util.Map;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "task_step")
public class TaskStep extends AuditableEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "task_step_id")
    private Long taskStepId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "workflow_task_id")
    private WorkflowTask workflowTask;

    @Column(name = "step_name")
    private String stepName;

    @Column(name = "step_type")
    private String stepType;

    @Column(name = "action", nullable=false)
    private String action;

    @JdbcTypeCode(SqlTypes.JSON) @Column(name="static_config",columnDefinition="jsonb",nullable=false)
    private Map<String,Object> staticConfig;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name="input_contract",columnDefinition="jsonb",nullable=false)
    private Map<String,Object> inputContract;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name="output_mapping",columnDefinition="jsonb",nullable=false)
    private Map<String,Object> outputMapping;

    @Column(name = "description", columnDefinition = "text")
    private String description;

    @Column(name = "sequence_no")
    private Integer sequenceNo;

    @Column(name = "param_in", columnDefinition = "text")
    private String paramIn;

    @Column(name = "param_out", columnDefinition = "text")
    private String paramOut;

    @Column(name = "timeout_seconds")
    private Integer timeoutSeconds;

    @Column(name = "retry_count")
    private Integer retryCount;

    @Column(name = "retry_delay_seconds")
    private Integer retryDelaySeconds;

    @Column(name = "condition_expression")
    private String conditionExpression;

    @Column(name = "status") @Enumerated(EnumType.STRING)
    private DefinitionStatus status;
}
