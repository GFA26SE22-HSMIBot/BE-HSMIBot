package com.hsmibot.environment.entity;

import com.hsmibot.house.entity.House;
import com.hsmibot.robot.entity.Robot;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Exactly one row per House + robot + metric + anomaly type. It holds the current state machine
 * position and the last notification time, so a Backend restart during an ACTIVE episode or inside
 * a cooldown resumes instead of re-notifying. Telemetry samples themselves are never stored here.
 */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "environment_episode")
public class EnvironmentEpisode {
    public static final String NORMAL = "NORMAL";
    public static final String PENDING = "PENDING";
    public static final String ACTIVE = "ACTIVE";
    public static final String RECOVERED = "RECOVERED";

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "environment_episode_id") private Long environmentEpisodeId;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "house_id") private House house;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "robot_id") private Robot robot;
    /** The {@code sensor_threshold.metric} this episode judges: SMOKE, TEMPERATURE, HUMIDITY, AIR_QUALITY. */
    @Column(name = "metric") private String metric;
    @Column(name = "anomaly_type") private String anomalyType;
    @Column(name = "state") private String state;
    @Column(name = "severity") private String severity;
    @Column(name = "last_value") private BigDecimal lastValue;
    @Column(name = "first_breach_at") private LocalDateTime firstBreachAt;
    @Column(name = "activated_at") private LocalDateTime activatedAt;
    @Column(name = "recovery_since") private LocalDateTime recoverySince;
    @Column(name = "closed_at") private LocalDateTime closedAt;
    /** Last VALID observation of this sensor. A gap here breaks the debounce chain. */
    @Column(name = "last_observed_at") private LocalDateTime lastObservedAt;
    @Column(name = "last_notified_at") private LocalDateTime lastNotifiedAt;
    @Column(name = "episode_seq") private Long episodeSeq;
    @Column(name = "alert_id") private Long alertId;
    @Column(name = "updated_at") private LocalDateTime updatedAt;
}
