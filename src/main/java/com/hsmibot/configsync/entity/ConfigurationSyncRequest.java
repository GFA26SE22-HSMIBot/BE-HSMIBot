package com.hsmibot.configsync.entity;

import com.hsmibot.robot.entity.Robot;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import java.time.Instant;

/** Immutable snapshot and durable explicit request; never created by a mapping SAVE. */
@Entity @Table(name="robot_configuration_sync")
@Getter @Setter @NoArgsConstructor
public class ConfigurationSyncRequest {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY)
    private Long id;
    @Column(name="request_id", nullable=false, unique=true, length=36)
    private String requestId;
    @ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="robot_id", nullable=false)
    private Robot robot;
    @Column(name="map_id", nullable=false)
    private Long mapId;
    @Column(name="config_version", nullable=false)
    private long configVersion;
    @Column(name="configuration_hash", nullable=false, length=64)
    private String configurationHash;
    @Column(name="snapshot_sha256", nullable=false, length=64)
    private String snapshotSha256;
    @Column(name="snapshot_json", nullable=false, columnDefinition="text")
    private String snapshotJson;
    @Column(nullable=false, length=24)
    private String status;
    @Column(name="created_by_account_id", nullable=false)
    private Long createdByAccountId;
    @Column(name="created_at", nullable=false)
    private Instant createdAt;
    @Column(name="completed_at")
    private Instant completedAt;
    @Column(name="last_notified_at")
    private Instant lastNotifiedAt;
    @Column(name="error_code", length=64)
    private String errorCode;
    @Column(name="ack_fingerprint", length=64)
    private String ackFingerprint;
}
