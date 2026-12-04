package com.hsmibot.alert.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "alert_observation")
public class AlertObservationEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "observation_id")
    private Long observationId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "alert_id", nullable = false)
    private Alert alert;

    @Column(name = "observation_key", nullable = false, unique = true)
    private String observationKey;

    @Column(name = "source_type", nullable = false)
    private String sourceType;

    @Column(name = "observed_value", precision = 38, scale = 18)
    private BigDecimal observedValue;

    @Column(name = "unit")
    private String unit;

    @Column(name = "threshold_value", precision = 38, scale = 18)
    private BigDecimal thresholdValue;

    @Column(name = "confidence")
    private Double confidence;

    @Column(name = "observed_at", nullable = false)
    private Instant observedAt;

    @Column(name = "zone_id")
    private Long zoneId;

    @Column(name = "zone_name_snapshot")
    private String zoneNameSnapshot;

    @Column(name = "position_x", precision = 38, scale = 18)
    private BigDecimal positionX;

    @Column(name = "position_y", precision = 38, scale = 18)
    private BigDecimal positionY;

    @Column(name = "location_status")
    private String locationStatus;

    @Column(name = "media_id")
    private Long mediaId;

    @Column(name = "robot_id")
    private Long robotId;

    @Column(name = "config_version")
    private Long configVersion;

    @Column(name = "image_source")
    private String imageSource;

    @Column(name = "bbox_json")
    private String bboxJson;

    @Column(name = "video_media_id")
    private Long videoMediaId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();
}
