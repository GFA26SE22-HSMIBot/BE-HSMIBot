package com.hsmibot.alert.entity;

import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.mapping.entity.Zone;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import com.hsmibot.common.entity.AuditableEntity;

import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@Entity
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
}
