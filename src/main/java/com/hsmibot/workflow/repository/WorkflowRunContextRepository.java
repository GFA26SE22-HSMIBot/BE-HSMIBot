package com.hsmibot.workflow.repository;
import com.hsmibot.workflow.entity.WorkflowRunContext; import org.springframework.data.jpa.repository.JpaRepository; import java.util.Optional;
public interface WorkflowRunContextRepository extends JpaRepository<WorkflowRunContext,Long> { Optional<WorkflowRunContext> findByWorkflowRunRunId(Long runId); }
