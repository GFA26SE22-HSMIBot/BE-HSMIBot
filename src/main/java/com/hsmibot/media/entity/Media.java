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
}
