package com.hsmibot.house.entity;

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
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalTime;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "away_mode")
public class AwayMode extends AuditableEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "away_mode_id")
    private Long awayModeId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "house_id")
    private House house;

    @Column(name = "timezone", nullable = false)
    private String timezone = "Asia/Ho_Chi_Minh";

    @Column(name = "mode_name")
    private String modeName;

    @Column(name = "enabled")
    private Boolean enabled;

    @Column(name = "start_time")
    private LocalTime startTime;

    @Column(name = "end_time")
    private LocalTime endTime;

    @Column(name = "trigger_type")
    private String triggerType;

    @Column(name = "timeout_seconds")
    private Integer timeoutSeconds;

    @Column(name = "movement_detection_enabled")
    private Boolean movementDetectionEnabled;

    @Column(name = "intrusion_detection_enabled")
    private Boolean intrusionDetectionEnabled;

    @Column(name = "fire_detection_enabled")
    private Boolean fireDetectionEnabled;

    @Column(name = "notification_enabled")
    private Boolean notificationEnabled;
}
