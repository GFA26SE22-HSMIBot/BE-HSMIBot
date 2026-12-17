package com.hsmibot.mission.repository;
import com.hsmibot.mission.entity.MissionTask;
import com.hsmibot.mission.execution.MissionExecutionService.TaskDetail;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
public interface MissionTaskRepository extends JpaRepository<MissionTask,Long> {
    @Query("""
        select new com.hsmibot.mission.execution.MissionExecutionService$TaskDetail(
            t.missionTaskId, t.taskName, t.sequenceNo, t.status)
        from MissionTask t where t.mission.missionId = :id order by t.sequenceNo
        """)
    List<TaskDetail> details(@Param("id") Long missionId);

    List<MissionTask> findByMissionMissionIdOrderBySequenceNo(Long missionId);
}
