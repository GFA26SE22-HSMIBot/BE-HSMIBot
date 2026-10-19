package com.hsmibot.mission.repository;
import com.hsmibot.mission.entity.MissionTask;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
public interface MissionTaskRepository extends JpaRepository<MissionTask,Long> {
    List<MissionTask> findByMissionMissionIdOrderBySequenceNo(Long missionId);
}
