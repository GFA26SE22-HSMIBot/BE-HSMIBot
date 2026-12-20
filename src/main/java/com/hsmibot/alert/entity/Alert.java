package com.hsmibot.alert.entity;

import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.mapping.entity.Zone;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import com.hsmibot.common.entity.AuditableEntity;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "alert")
public class Alert extends AuditableEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "alert_id") private Long alertId;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "mission_event_id") private MissionEvent missionEvent;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "zone_id") private Zone zone;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "house_id") private com.hsmibot.house.entity.House house;
    @Column(name = "dedupe_key", unique = true) private String dedupeKey;
    @Column(name = "cooldown_key") private String cooldownKey;
    @Column(name = "cooldown_until") private LocalDateTime cooldownUntil;
    @Column(name = "alert_type") private String alertType;
    @Column(name = "severity") private String severity;
    @Column(name = "title") private String title;
    @Column(name = "message", columnDefinition = "text") private String message;
    @Column(name = "source") private String source;
    @Column(name = "status") private String status;
    @Column(name = "acknowledged_at") private LocalDateTime acknowledgedAt;
    @Column(name = "resolved_at") private LocalDateTime resolvedAt;

    /** FIRE_SAFETY / INTRUSION / ENVIRONMENTAL — null for legacy alerts. */
    @Column(name = "category") private String category;
    @Column(name = "robot_id") private Long robotId;
    @Column(name = "correlation_key") private String correlationKey;
    @Column(name = "map_id") private Long mapId;
    @Column(name = "map_version") private String mapVersion;
    @Column(name = "location_map_hash", length = 64) private String locationMapHash;
    @Column(name = "location_resolved_at") private Instant locationResolvedAt;
    @Column(name = "zone_name_snapshot") private String zoneNameSnapshot;
    @Column(name = "position_x", precision = 38, scale = 18) private BigDecimal positionX;
    @Column(name = "position_y", precision = 38, scale = 18) private BigDecimal positionY;
    @Column(name = "robot_yaw", precision = 38, scale = 18) private BigDecimal robotYaw;
    @Column(name = "pose_timestamp") private Instant poseTimestamp;
    @Column(name = "observation_timestamp") private Instant observationTimestamp;
    @Column(name = "location_status") private String locationStatus;
    @Column(name = "location_source") private String locationSource;
    @Column(name = "first_detected_at") private Instant firstDetectedAt;
    @Column(name = "last_detected_at") private Instant lastDetectedAt;
    @Column(name = "has_ai_fire", nullable = false) private boolean hasAiFire;
    @Column(name = "has_smoke", nullable = false) private boolean hasSmoke;
    @Column(name = "has_temperature", nullable = false) private boolean hasTemperature;
}
