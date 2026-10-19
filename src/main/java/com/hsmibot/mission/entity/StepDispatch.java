package com.hsmibot.mission.entity;
import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;
@Getter @Setter @NoArgsConstructor @Entity @Table(name="step_dispatch")
public class StepDispatch {
    @Id @Column(length=36) private String dispatchId;
    @Column(nullable=false) private Long missionId;
    @Column(nullable=false,unique=true) private Long missionStepId;
    @Column(nullable=false) private Long robotId;
    @Column(nullable=false,length=36) private String runId;
    @Column(nullable=false,length=64) private String executionStepId;
    @Column(nullable=false,length=32) private String status;
    @Column(nullable=false,columnDefinition="text") private String requestData;
    @Column(columnDefinition="text") private String resultData;
    @Column(nullable=false) private LocalDateTime createdAt;
    @Column(nullable=false) private LocalDateTime deadline;
    private LocalDateTime completedAt;
}
