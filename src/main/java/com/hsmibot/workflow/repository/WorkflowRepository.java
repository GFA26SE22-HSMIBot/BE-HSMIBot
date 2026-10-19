package com.hsmibot.workflow.repository;
import com.hsmibot.workflow.entity.Workflow; import org.springframework.data.jpa.repository.JpaRepository;
public interface WorkflowRepository extends JpaRepository<Workflow,Long> { }
