package com.hsmibot.mission.repository;

import com.hsmibot.mission.entity.Mission;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.time.LocalDateTime;
import java.util.Optional;

public interface MissionRepository extends JpaRepository<Mission, Long> {
    @Query("select m from Mission m where m.missionId=:id and m.robot.house.houseId=:houseId")
    Optional<Mission> findInHouse(@Param("id") Long id, @Param("houseId") Long houseId);
    @Query("select m from Mission m where m.robot.house.houseId=:houseId and (:status is null or m.status=:status) and (:robotId is null or m.robot.robotId=:robotId) and (:from is null or m.createdAt>=:from) and (:to is null or m.createdAt<:to)")
    Page<Mission> search(@Param("houseId") Long houseId, @Param("status") String status, @Param("robotId") Long robotId, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to, Pageable page);
}
