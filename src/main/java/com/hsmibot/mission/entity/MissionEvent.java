package com.hsmibot.mission.entity;

import com.hsmibot.mapping.entity.Zone;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "mission_event")
public class MissionEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "mission_event_id")
    private Long missionEventId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "mission_id")
    private Mission mission;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "mission_step_id")
    private MissionStep missionStep;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "robot_id")
    private Robot robot;

    @Column(name = "event_type")
    private String eventType;

    @Column(name = "severity")
    private String severity;

    @Column(name = "source")
    private String source;

    @Column(name = "title")
    private String title;

    @Column(name = "description", columnDefinition = "text")
    private String description;

    @Column(name = "sensor_type")
    private String sensorType;

    @Column(name = "sensor_value")
    private BigDecimal sensorValue;

    @Column(name = "sensor_unit")
    private String sensorUnit;

    @Column(name = "detected_position_x")
    private BigDecimal detectedPositionX;

    @Column(name = "detected_position_y")
    private BigDecimal detectedPositionY;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "detected_zone_id")
    private Zone detectedZone;

    @Column(name = "confidence_score")
    private BigDecimal confidenceScore;

    @Column(name = "event_data", columnDefinition = "text")
    private String eventData;

    @Column(name = "occurred_at")
    private LocalDateTime occurredAt;

    @Column(name = "idempotency_key", unique = true, length = 128)
    private String idempotencyKey;
}
