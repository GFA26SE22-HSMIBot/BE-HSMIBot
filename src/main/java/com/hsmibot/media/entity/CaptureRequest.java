package com.hsmibot.media.entity;

import com.hsmibot.house.entity.House;
import com.hsmibot.robot.entity.Robot;
import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;
import java.util.UUID;

/** Immutable ownership and capture parameters; independent of Mission/Step. */
@Entity @Table(name="media_capture_request") @Getter @Setter @NoArgsConstructor
public class CaptureRequest {
    @Id @Column(name="request_id") private UUID requestId;
    @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="house_id",updatable=false) private House house;
    @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="robot_id",updatable=false) private Robot robot;
    @Column(name="mode",nullable=false,length=8,updatable=false) private String mode;
    @Column(name="duration_seconds",updatable=false) private Integer durationSeconds;
    @Column(name="origin",nullable=false,length=8,updatable=false) private String origin;
    @Column(name="status",nullable=false,length=16) private String status;
    @Column(name="claim_token",unique=true) private UUID claimToken;
    @Column(name="local_mime_type",length=128) private String localMimeType;
    @Column(name="local_size_bytes") private Long localSizeBytes;
    @Column(name="local_sha256",length=64) private String localSha256;
    @Column(name="local_duration_seconds") private Double localDurationSeconds;
    @Column(name="error_code",length=80) private String errorCode;
    @Column(name="created_at",nullable=false,updatable=false) private LocalDateTime createdAt;
    @Column(name="updated_at",nullable=false) private LocalDateTime updatedAt;
    @Column(name="queue_expires_at",updatable=false) private LocalDateTime queueExpiresAt;
    @Column(name="cancellation_reason",length=24) private String cancellationReason;
}
