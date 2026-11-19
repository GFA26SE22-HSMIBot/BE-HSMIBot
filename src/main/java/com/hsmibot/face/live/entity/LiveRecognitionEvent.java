package com.hsmibot.face.live.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import java.time.Instant;

@Getter @Setter @NoArgsConstructor @Entity
@Table(name = "live_recognition_event")
public class LiveRecognitionEvent {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "live_recognition_event_id") private Long liveRecognitionEventId;
    @Column(name = "house_id", nullable = false) private Long houseId;
    @Column(name = "robot_id", nullable = false) private Long robotId;
    @Column(name = "event_key", nullable = false, unique = true, length = 128) private String eventKey;
    @Column(name = "status", nullable = false, length = 16) private String status;
    @Column(name = "reason", length = 64) private String reason;
    @Column(name = "subject_kind", length = 16) private String subjectKind;
    @Column(name = "subject_id") private Long subjectId;
    @Column(name = "display_name", length = 120) private String displayName;
    @Column(name = "similarity") private Double similarity;
    @Column(name = "margin") private Double margin;
    @Column(name = "evidence_storage_key", length = 255) private String evidenceStorageKey;
    @Column(name = "evidence_content_type", length = 32) private String evidenceContentType;
    @Column(name = "evidence_size_bytes") private Long evidenceSizeBytes;
    @Column(name = "media_id") private Long mediaId;
    @Column(name = "alert_id") private Long alertId;
    @Column(name = "bbox_json", columnDefinition = "text") private String bboxJson;
    @Column(name = "model_fingerprint", length = 64) private String modelFingerprint;
    @Column(name = "live_recognition_episode_id") private Long liveRecognitionEpisodeId;
    @Column(name = "camera_track_id", length = 64) private String cameraTrackId;
    @Column(name = "captured_at", nullable = false) private Instant capturedAt;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
}
