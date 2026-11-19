package com.hsmibot.face.live.repository;

import com.hsmibot.face.live.entity.LiveRecognitionEpisode;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface LiveRecognitionEpisodeRepository extends JpaRepository<LiveRecognitionEpisode, Long> {
    Optional<LiveRecognitionEpisode> findByRobotIdAndCameraTrackIdAndStatus(
            Long robotId, String cameraTrackId, String status);
    List<LiveRecognitionEpisode> findByStatusAndLastSeenAtBefore(String status, Instant cutoff);
}
