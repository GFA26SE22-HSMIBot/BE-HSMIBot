package com.hsmibot.workflow.entity;

import com.hsmibot.common.entity.AuditableEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "workflow")
public class Workflow extends AuditableEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "workflow_id")
    private Long workflowId;

    @Column(name = "workflow_name")
    private String workflowName;

    @Column(name = "description", columnDefinition = "text")
    private String description;

    @Column(name = "workflow_type")
    private String workflowType;

    @Column(name = "version")
    private String version;

    @Column(name = "status")
    private String status;

    @Column(name = "is_template")
    private Boolean template;
}
