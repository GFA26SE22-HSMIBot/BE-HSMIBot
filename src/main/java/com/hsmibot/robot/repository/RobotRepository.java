package com.hsmibot.robot.repository;

import com.hsmibot.robot.entity.Robot;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface RobotRepository extends JpaRepository<Robot, Long> {
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select r from Robot r where r.robotId=:id")
    Optional<Robot> lock(@org.springframework.data.repository.query.Param("id") Long id);
    Optional<Robot> findByRobotIdAndHouseHouseId(Long robotId, Long houseId);
    Optional<Robot> findFirstByHouseHouseIdAndStatusOrderByRobotId(Long houseId, String status);
    List<Robot> findByHouseHouseIdOrderByRobotId(Long houseId);
    boolean existsBySerialNumberIgnoreCase(String serialNumber);
}
