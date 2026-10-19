package com.hsmibot.workflow.repository;
import com.hsmibot.workflow.entity.StepRun; import org.springframework.data.jpa.repository.*; import org.springframework.data.repository.query.Param; import java.util.*;
public interface StepRunRepository extends JpaRepository<StepRun,Long> {
 @Query("select s from StepRun s join fetch s.taskStep ts join fetch s.taskRun tr where tr.taskRunId=:id order by ts.sequenceNo, s.stepRunId")
 List<StepRun> findByTaskRunTaskRunIdOrderByCreatedAtAsc(@Param("id") Long id);
 @Query("select s from StepRun s join fetch s.taskStep ts join fetch s.taskRun tr join tr.workflowRun r where r.runId=:runId order by tr.sequenceNo, ts.sequenceNo, s.stepRunId")
 List<StepRun> findByTaskRunWorkflowRunRunIdOrderByCreatedAtAsc(@Param("runId") Long runId);
 List<StepRun> findByStatusIn(Collection<String> statuses);
 List<StepRun> findByStatusAndActionIn(String status,Collection<String> actions);
}
