package com.hsmibot.robot.repository;

import com.hsmibot.robot.entity.Robot;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface RobotRepository extends JpaRepository<Robot, Long> {
    Optional<Robot> findByRobotIdAndHouseHouseId(Long robotId, Long houseId);
}
