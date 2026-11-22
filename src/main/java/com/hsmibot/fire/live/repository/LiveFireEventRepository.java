package com.hsmibot.fire.live.repository;

import com.hsmibot.fire.live.entity.LiveFireEvent;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface LiveFireEventRepository extends JpaRepository<LiveFireEvent, Long> {
    Optional<LiveFireEvent> findByEventKey(String eventKey);
    List<LiveFireEvent> findByHouseIdOrderByCreatedAtDesc(Long houseId, Pageable pageable);
    Optional<LiveFireEvent> findByLiveFireEventIdAndHouseId(Long id, Long houseId);
    Optional<LiveFireEvent> findFirstByMediaId(Long mediaId);
}