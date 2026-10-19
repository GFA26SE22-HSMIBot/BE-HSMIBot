package com.hsmibot.workflow.repository;
import com.hsmibot.workflow.entity.TaskStep; import org.springframework.data.jpa.repository.*; import org.springframework.data.repository.query.Param; import java.util.*;
public interface TaskStepRepository extends JpaRepository<TaskStep,Long> {
    List<TaskStep> findByWorkflowTaskWorkflowTaskIdOrderBySequenceNoAsc(Long id);
    @Query("select s from TaskStep s join s.workflowTask t where t.workflow.workflowId=:workflowId order by t.sequenceNo, s.sequenceNo")
    List<TaskStep> findByWorkflowTaskWorkflowWorkflowIdOrderByWorkflowTaskSequenceNoAscSequenceNoAsc(@Param("workflowId") Long workflowId);
 List<TaskStep> findByWorkflowTaskWorkflowTaskIdOrderBySequenceNo(Long taskId);
 Optional<TaskStep> findByWorkflowTaskWorkflowTaskIdAndTaskStepId(Long taskId,Long stepId);
 long countByWorkflowTaskWorkflowTaskId(Long taskId);
 void deleteByWorkflowTaskWorkflowTaskId(Long taskId);
}
