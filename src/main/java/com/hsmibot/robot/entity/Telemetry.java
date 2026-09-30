package com.hsmibot.robot.entity;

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
@Table(name = "telemetry")
public class Telemetry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "telemetry_id")
    private Long telemetryId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "robot_id")
    private Robot robot;

    @Column(name = "battery_level")
    private BigDecimal batteryLevel;

    @Column(name = "battery_voltage")
    private BigDecimal batteryVoltage;

    @Column(name = "cpu_usage")
    private BigDecimal cpuUsage;

    @Column(name = "memory_usage")
    private BigDecimal memoryUsage;

    @Column(name = "temperature")
    private BigDecimal temperature;

    @Column(name = "position_x")
    private BigDecimal positionX;

    @Column(name = "position_y")
    private BigDecimal positionY;

    @Column(name = "orientation")
    private BigDecimal orientation;

    @Column(name = "linear_velocity")
    private BigDecimal linearVelocity;

    @Column(name = "angular_velocity")
    private BigDecimal angularVelocity;

    @Column(name = "robot_status")
    private String robotStatus;

    @Column(name = "network_status")
    private String networkStatus;

    @Column(name = "recorded_at")
    private LocalDateTime recordedAt;
}
