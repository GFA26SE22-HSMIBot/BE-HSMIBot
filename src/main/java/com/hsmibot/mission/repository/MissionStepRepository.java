package com.hsmibot.mission.repository;
import com.hsmibot.mission.entity.MissionStep;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.List;
public interface MissionStepRepository extends JpaRepository<MissionStep,Long> {
    @Query("select s from MissionStep s where s.missionTask.mission.missionId=:id order by s.missionTask.sequenceNo,s.sequenceNo")
    List<MissionStep> ordered(@Param("id") Long missionId);
}
