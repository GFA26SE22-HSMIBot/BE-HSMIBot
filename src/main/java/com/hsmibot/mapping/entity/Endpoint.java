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
@Table(name = "endpoint")
public class Endpoint extends AuditableEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "endpoint_id")
    private Long endpointId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "map_id")
    private RobotMap map;

    @Column(name = "endpoint_name")
    private String endpointName;

    @Column(name = "endpoint_type")
    private String endpointType;

    @Column(name = "description", columnDefinition = "text")
    private String description;

    @Column(name = "position_x", precision=38, scale=18)
    private BigDecimal positionX;

    @Column(name = "position_y", precision=38, scale=18)
    private BigDecimal positionY;

    @Column(name = "orientation", precision=38, scale=18)
    private BigDecimal orientation;

    @Column(name = "tolerance")
    private BigDecimal tolerance;

    @Column(name = "status")
    private String status;

    @Column(name="endpoint_key",nullable=false)
    private String endpointKey;
    @Column(name="frame_id",nullable=false)
    private String frameId;
    /** The Zone this Endpoint is patrolled in (same Map), or null; set only through the Zone's Endpoint list. */
    @Column(name="zone_id")
    private Long zoneId;
    /** Patrol position inside that Zone, from 1; null exactly when zoneId is null. */
    @Column(name="zone_sequence_no")
    private Integer zoneSequenceNo;
}
