package com.hsmibot.workflow.repository;
import com.hsmibot.workflow.entity.WorkflowTask;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface WorkflowTaskRepository extends JpaRepository<WorkflowTask,Long> {
 List<WorkflowTask> findByWorkflowWorkflowIdOrderBySequenceNo(Long workflowId);
 Optional<WorkflowTask> findByWorkflowWorkflowIdAndWorkflowTaskId(Long workflowId,Long taskId);
 long countByWorkflowWorkflowId(Long workflowId);
 void deleteByWorkflowWorkflowId(Long workflowId);
 List<WorkflowTask> findByWorkflowWorkflowIdOrderBySequenceNoAsc(Long workflowId);
}
