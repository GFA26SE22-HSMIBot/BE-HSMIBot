package com.hsmibot.robot.repository;

import com.hsmibot.robot.entity.Telemetry;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.LocalDateTime;
import java.util.List;

public interface TelemetryRepository extends JpaRepository<Telemetry, Long> {
    List<Telemetry> findByRobotRobotIdAndRecordedAtBetweenOrderByRecordedAtAsc(Long robotId, LocalDateTime from, LocalDateTime to, Pageable page);
}
