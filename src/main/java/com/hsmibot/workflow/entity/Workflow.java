package com.hsmibot.workflow.entity;

import com.hsmibot.common.entity.AuditableEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.FetchType;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import com.hsmibot.house.entity.House;
import com.hsmibot.account.entity.Account;
import java.util.Map;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "workflow")
public class Workflow extends AuditableEntity {
    /** Backend-owned source of Direct Goal Missions; never listed, edited, scheduled or used for user Missions. */
    public static final String SYSTEM_DIRECT_GOAL = "SYSTEM_DIRECT_GOAL";
    /** Backend-owned one-step Workflow used by confirmed voice TTS Missions. */
    public static final String SYSTEM_VOICE_TTS = "SYSTEM_VOICE_TTS";
    /** Backend-owned per-command Workflow generated from a voice request. */
    public static final String SYSTEM_VOICE_COMMAND = "SYSTEM_VOICE_COMMAND";
    /** Backend-owned one-step DOCK after a non-stuck navigation failure; never listed or scheduled. */
    public static final String SYSTEM_RECOVERY_DOCK = "SYSTEM_RECOVERY_DOCK";
    public static boolean hidden(Workflow w) {
        return w != null && (SYSTEM_DIRECT_GOAL.equals(w.getWorkflowType()) || SYSTEM_RECOVERY_DOCK.equals(w.getWorkflowType())
            || SYSTEM_VOICE_TTS.equals(w.getWorkflowType()) || SYSTEM_VOICE_COMMAND.equals(w.getWorkflowType()));
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "workflow_id")
    private Long workflowId;

    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name="house_id",nullable=false)
    private House house;
    @Column(name="workflow_key",nullable=false) private UUID workflowKey;
    @Column(name="version_no",nullable=false) private Integer versionNo;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name="previous_workflow_id") private Workflow previousWorkflow;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name="variable_contract",columnDefinition="jsonb",nullable=false)
    private Map<String,Object> variableContract;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name="created_by_account_id") private Account createdBy;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name="updated_by_account_id") private Account updatedBy;

    @Column(name = "workflow_name")
    private String workflowName;

    @Column(name = "description", columnDefinition = "text")
    private String description;

    @Column(name = "workflow_type")
    private String workflowType;

    @Column(name = "version")
    private String version;

    @Column(name = "status") @Enumerated(EnumType.STRING)
    private WorkflowStatus status;

    @Column(name = "is_template")
    private Boolean template;

    /** The Map whose Endpoints/Zones the NAVIGATE steps use; null for workflows without NAVIGATE steps. */
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "map_id")
    private com.hsmibot.mapping.entity.RobotMap map;
}
