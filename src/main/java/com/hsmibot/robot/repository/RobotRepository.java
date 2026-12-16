package com.hsmibot.robot.repository;

import com.hsmibot.robot.entity.Robot;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Optional;

public interface RobotRepository extends JpaRepository<Robot, Long> {
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select r from Robot r where r.robotId=:id")
    Optional<Robot> lock(@org.springframework.data.repository.query.Param("id") Long id);
    @Modifying
    @Transactional
    @Query(value = """
            UPDATE robot SET current_zone_id = :zoneId
            WHERE robot_id = :robotId AND current_zone_id IS DISTINCT FROM :zoneId
              AND EXISTS (SELECT 1 FROM house h JOIN zone z ON z.map_id = h.active_map_id
                           WHERE h.house_id = robot.house_id AND z.zone_id = :zoneId
                             AND z.map_id = :mapId AND z.status = 'ACTIVE')
            """, nativeQuery = true)
    int setCurrentZone(@Param("robotId") Long robotId, @Param("zoneId") Long zoneId, @Param("mapId") Long mapId);

    @Modifying
    @Transactional
    @Query(value = "UPDATE robot SET current_zone_id = NULL WHERE robot_id = :robotId AND current_zone_id IS NOT NULL",
            nativeQuery = true)
    int clearCurrentZone(@Param("robotId") Long robotId);

    Optional<Robot> findByRobotIdAndHouseHouseId(Long robotId, Long houseId);
    Optional<Robot> findFirstByHouseHouseIdAndStatusOrderByRobotId(Long houseId, String status);
    List<Robot> findByHouseHouseIdOrderByRobotId(Long houseId);
    boolean existsBySerialNumberIgnoreCase(String serialNumber);
}
