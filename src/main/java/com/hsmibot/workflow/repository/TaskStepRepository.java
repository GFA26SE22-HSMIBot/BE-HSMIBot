package com.hsmibot.workflow.repository;
import com.hsmibot.workflow.entity.TaskStep;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface TaskStepRepository extends JpaRepository<TaskStep,Long> {
 List<TaskStep> findByWorkflowTaskWorkflowTaskIdOrderBySequenceNo(Long taskId);
 Optional<TaskStep> findByWorkflowTaskWorkflowTaskIdAndTaskStepId(Long taskId,Long stepId);
 long countByWorkflowTaskWorkflowTaskId(Long taskId);
 void deleteByWorkflowTaskWorkflowTaskId(Long taskId);
}
