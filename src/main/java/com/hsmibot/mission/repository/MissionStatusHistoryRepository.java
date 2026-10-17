package com.hsmibot.mission.repository;

import com.hsmibot.mission.entity.MissionStatusHistory;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.LocalDateTime;

public interface MissionStatusHistoryRepository extends JpaRepository<MissionStatusHistory, Long> {
    Page<MissionStatusHistory> findByMissionMissionIdOrderByOccurredAtDesc(Long missionId, Pageable page);
    Page<MissionStatusHistory> findByMissionRobotHouseHouseIdAndOccurredAtGreaterThanEqualAndOccurredAtLessThanOrderByOccurredAtDesc(Long houseId, LocalDateTime from, LocalDateTime to, Pageable page);
}
