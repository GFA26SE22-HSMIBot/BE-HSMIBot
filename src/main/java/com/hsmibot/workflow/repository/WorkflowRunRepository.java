package com.hsmibot.workflow.repository;
import com.hsmibot.workflow.entity.WorkflowRun; import org.springframework.data.jpa.repository.JpaRepository;
public interface WorkflowRunRepository extends JpaRepository<WorkflowRun,Long> { }
