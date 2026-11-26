package com.hsmibot.face.live.repository;

import com.hsmibot.face.live.entity.LiveRecognitionEvent;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface LiveRecognitionEventRepository extends JpaRepository<LiveRecognitionEvent, Long> {
    Optional<LiveRecognitionEvent> findByEventKey(String eventKey);
    List<LiveRecognitionEvent> findByHouseIdOrderByCreatedAtDesc(Long houseId, Pageable pageable);
    Optional<LiveRecognitionEvent> findByLiveRecognitionEventIdAndHouseId(Long id, Long houseId);
    Optional<LiveRecognitionEvent> findFirstByMediaId(Long mediaId);
}
