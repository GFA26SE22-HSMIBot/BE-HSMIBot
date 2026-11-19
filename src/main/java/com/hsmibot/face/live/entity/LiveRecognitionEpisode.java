package com.hsmibot.face.live.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import java.time.Instant;

@Getter @Setter @NoArgsConstructor @Entity
@Table(name = "live_recognition_episode")
public class LiveRecognitionEpisode {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "live_recognition_episode_id") private Long liveRecognitionEpisodeId;
    @Column(name = "house_id", nullable = false) private Long houseId;
    @Column(name = "robot_id", nullable = false) private Long robotId;
    @Column(name = "camera_track_id", nullable = false, length = 64) private String cameraTrackId;
    @Column(name = "subject_token", length = 64) private String subjectToken;
    @Column(name = "status", nullable = false, length = 16) private String status;
    @Column(name = "first_seen_at", nullable = false) private Instant firstSeenAt;
    @Column(name = "last_seen_at", nullable = false) private Instant lastSeenAt;
    @Column(name = "closed_at") private Instant closedAt;
    @Column(name = "alert_id") private Long alertId;
    @Column(name = "event_count", nullable = false) private int eventCount;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;
}
