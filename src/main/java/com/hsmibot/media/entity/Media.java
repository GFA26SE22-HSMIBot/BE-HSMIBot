package com.hsmibot.media.entity;

import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.alert.entity.Alert;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "media")
public class Media {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "media_id") private Long mediaId;
    @OneToOne(fetch=FetchType.LAZY) @JoinColumn(name="capture_request_id",unique=true,updatable=false) private CaptureRequest captureRequest;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "mission_event_id") private MissionEvent missionEvent;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "alert_id") private Alert alert;
    @Column(name = "media_type") private String mediaType;
    @Column(name = "file_name") private String fileName;
    @Column(name = "file_path") private String filePath;
    @Column(name = "thumbnail_path") private String thumbnailPath;
    @Column(name = "mime_type") private String mimeType;
    @Column(name = "file_size") private Long fileSize;
    @Column(name = "duration") private Integer duration;
    @Column(name = "captured_at") private LocalDateTime capturedAt;
    @Column(name = "created_at") private LocalDateTime createdAt;
    @Column(name = "upload_status") private String uploadStatus;
    @Column(name = "upload_error", columnDefinition = "text") private String uploadError;
    @Column(name = "uploaded_at") private LocalDateTime uploadedAt;
    @Column(name = "object_key", length = 512) private String objectKey;
    @Column(name = "storage_url", columnDefinition = "text") private String storageUrl;
    @Column(name = "upload_attempt") private Integer uploadAttempt;
    @Column(name = "last_upload_attempt_at") private LocalDateTime lastUploadAttemptAt;
    /** ROBOT_EVENT, USER_REQUEST or FACE_REGISTRATION; null = unknown origin (legacy), never auto-deleted. */
    @Column(name = "media_source", length = 32) private String mediaSource;
    /** KNOWN, UNKNOWN, UNVERIFIED, FIRE or MOTION once the event is classified; null = unclassified. */
    @Column(name = "retention_class", length = 32) private String retentionClass;
    @Column(name = "pinned", nullable = false) private boolean pinned;
    /** Only ROBOT_EVENT media expires; set from uploadedAt by MediaRetentionPolicy. */
    @Column(name = "expires_at") private LocalDateTime expiresAt;
    @Column(name = "deleted_at") private LocalDateTime deletedAt;
    @Column(name = "cleanup_attempted_at") private LocalDateTime cleanupAttemptedAt;
    @Column(name = "storage_provider", length = 32) private String storageProvider;
    @Column(name = "storage_sha256", length = 64) private String storageSha256;
    @Column(name = "storage_size_bytes") private Long storageSizeBytes;
    @Column(name = "storage_migrated_at", precision = 6) private LocalDateTime storageMigratedAt;
}
