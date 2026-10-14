package com.hsmibot.mapping.entity;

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

import java.math.BigDecimal;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "zone")
public class Zone extends AuditableEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "zone_id")
    private Long zoneId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "map_id")
    private RobotMap map;

    @Column(name = "zone_name")
    private String zoneName;

    @Column(name = "zone_type")
    private String zoneType;

    @Column(name = "description", columnDefinition = "text")
    private String description;

    @Column(name = "boundary_data", columnDefinition = "text")
    private String boundaryData;

    @Column(name = "priority")
    private Integer priority;

    @Column(name = "restricted")
    private Boolean restricted;

    @Column(name = "speed_limit")
    private BigDecimal speedLimit;

    @Column(name = "allowed_robot")
    private Boolean allowedRobot;

    @Column(name = "status")
    private String status;

    @Column(name="zone_key",nullable=false)
    private String zoneKey;
    @Column(name="frame_id",nullable=false)
    private String frameId;
    @Column(name="wall_following_enabled",nullable=false)
    private boolean wallFollowingEnabled;
}
