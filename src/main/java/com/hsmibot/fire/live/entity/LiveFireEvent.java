package com.hsmibot.fire.live.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import java.time.Instant;

@Getter @Setter @NoArgsConstructor @Entity
@Table(name = "live_fire_event")
public class LiveFireEvent {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "live_fire_event_id") private Long liveFireEventId;
    @Column(name = "house_id", nullable = false) private Long houseId;
    @Column(name = "robot_id", nullable = false) private Long robotId;
    @Column(name = "event_key", nullable = false, unique = true, length = 128) private String eventKey;
    @Column(name = "label", nullable = false, length = 32) private String label;
    @Column(name = "confidence", nullable = false) private Double confidence;
    @Column(name = "bbox_json", columnDefinition = "text") private String bboxJson;
    @Column(name = "detections_json", columnDefinition = "text") private String detectionsJson;
    @Column(name = "evidence_content_type", length = 32) private String evidenceContentType;
    @Column(name = "evidence_size_bytes") private Long evidenceSizeBytes;
    @Column(name = "media_id") private Long mediaId;
    @Column(name = "alert_id") private Long alertId;
    @Column(name = "model_version", length = 128) private String modelVersion;
    @Column(name = "latency_ms") private Integer latencyMs;
    @Column(name = "captured_at", nullable = false) private Instant capturedAt;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
}