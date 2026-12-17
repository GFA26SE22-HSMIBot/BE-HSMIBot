package com.hsmibot.mission.repository;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.mission.execution.MissionExecutionService.StepDetail;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.List;
public interface MissionStepRepository extends JpaRepository<MissionStep,Long> {
    @Query("""
        select new com.hsmibot.mission.execution.MissionExecutionService$StepDetail(
            s.missionStepId, t.missionTaskId, s.sequenceNo, s.stepType, s.action,
            s.status, s.inputData, s.outputData, s.errorMessage, s.startedAt, s.completedAt)
        from MissionStep s join s.missionTask t
        where t.mission.missionId = :id order by t.sequenceNo, s.sequenceNo
        """)
    List<StepDetail> details(@Param("id") Long missionId);

    @Query("select s from MissionStep s where s.missionTask.mission.missionId=:id order by s.missionTask.sequenceNo,s.sequenceNo")
    List<MissionStep> ordered(@Param("id") Long missionId);
    /** Robot vision steps whose uploaded evidence awaits Backend face analysis (see MissionExecutionService.awaitAnalysis). */
    @Query("select s.missionStepId from MissionStep s where s.status='RUNNING' and s.action='ANALYZE_VISION' and s.outputData is not null"
        +" and s.missionTask.mission.status='RUNNING' order by s.missionStepId")
    List<Long> awaitingAnalysis(org.springframework.data.domain.Pageable page);
}
