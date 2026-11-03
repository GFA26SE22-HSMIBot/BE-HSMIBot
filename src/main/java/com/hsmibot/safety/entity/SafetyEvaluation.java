package com.hsmibot.safety.entity;

import com.hsmibot.house.entity.House;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.robot.entity.Robot;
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

import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "safety_evaluation")
public class SafetyEvaluation {
    public static final String NORMAL = "NORMAL";
    public static final String UNEVALUATED = "UNEVALUATED";
    public static final String ALERTED = "ALERTED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "safety_evaluation_id")
    private Long safetyEvaluationId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "house_id", nullable = false)
    private House house;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "robot_id", nullable = false)
    private Robot robot;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "mission_id", nullable = false)
    private Mission mission;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "mission_step_id", nullable = false, unique = true)
    private MissionStep missionStep;

    @Column(name = "outcome", nullable = false, length = 32)
    private String outcome;

    @Column(name = "detail", length = 2000)
    private String detail;

    @Column(name = "alert_id")
    private Long alertId;

    @Column(name = "evaluated_at", nullable = false)
    private LocalDateTime evaluatedAt;
}
