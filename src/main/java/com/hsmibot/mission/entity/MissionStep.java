package com.hsmibot.mission.entity;

import com.hsmibot.workflow.entity.TaskStep;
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
@Table(name = "mission_step")
public class MissionStep {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "mission_step_id")
    private Long missionStepId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "mission_task_id")
    private MissionTask missionTask;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "task_step_id")
    private TaskStep taskStep;

    @Column(name = "sequence_no")
    private Integer sequenceNo;

    @Column(name = "step_type")
    private String stepType;

    @Column(name="action") private String action;

    @Column(name = "status")
    private String status;

    @Column(name = "input_data", columnDefinition = "text")
    private String inputData;

    @Column(name = "output_data", columnDefinition = "text")
    private String outputData;

    @Column(name = "actual_position_x")
    private BigDecimal actualPositionX;

    @Column(name = "actual_position_y")
    private BigDecimal actualPositionY;

    @Column(name = "error_message", columnDefinition = "text")
    private String errorMessage;

    @Column(name = "retry_count")
    private Integer retryCount;

    @Column(name = "started_at")
    private LocalDateTime startedAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;
}
