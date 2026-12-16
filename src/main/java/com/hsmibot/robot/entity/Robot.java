package com.hsmibot.robot.entity;

import com.hsmibot.common.entity.AuditableEntity;
import com.hsmibot.house.entity.House;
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
@Table(name = "robot")
public class Robot extends AuditableEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "robot_id")
    private Long robotId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "house_id")
    private House house;

    @Column(name = "robot_name")
    private String robotName;

    @Column(name = "serial_number")
    private String serialNumber;

    @Column(name = "model")
    private String model;

    @Column(name = "firmware_version")
    private String firmwareVersion;

    @Column(name = "hardware_version")
    private String hardwareVersion;

    @Column(name = "ip_address")
    private String ipAddress;

    @Column(name = "mac_address")
    private String macAddress;

    @Column(name = "status")
    private String status;

    @Column(name = "battery_level")
    private BigDecimal batteryLevel;

    @Column(name = "battery_voltage")
    private BigDecimal batteryVoltage;

    // Written by the conditional telemetry update; regular Robot saves never overwrite it.
    @Column(name = "current_zone_id", insertable = false, updatable = false)
    private Long currentZoneId;

    @Column(name = "last_position_x")
    private BigDecimal lastPositionX;

    @Column(name = "last_position_y")
    private BigDecimal lastPositionY;

    @Column(name = "last_orientation")
    private BigDecimal lastOrientation;

    @Column(name = "last_seen_at")
    private LocalDateTime lastSeenAt;

    @Column(name="applied_configuration_version")
    private Long appliedConfigurationVersion;
    @Column(name="applied_configuration_hash", length=64)
    private String appliedConfigurationHash;
    @Column(name="applied_configuration_request_id", length=36)
    private String appliedConfigurationRequestId;
    @Column(name="configuration_synced_at")
    private java.time.Instant configurationSyncedAt;
}
