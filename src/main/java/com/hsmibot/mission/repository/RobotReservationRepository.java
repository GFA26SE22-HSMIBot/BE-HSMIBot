package com.hsmibot.mission.repository;
import com.hsmibot.mission.entity.RobotReservation;
import org.springframework.data.jpa.repository.JpaRepository;
public interface RobotReservationRepository extends JpaRepository<RobotReservation,Long> {
    void deleteByMissionId(Long missionId);
}
