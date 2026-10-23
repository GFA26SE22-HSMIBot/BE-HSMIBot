package com.hsmibot.workflow.repository;
import com.hsmibot.workflow.entity.WorkflowRun; import org.springframework.data.jpa.repository.JpaRepository;
public interface WorkflowRunRepository extends JpaRepository<WorkflowRun,Long> {
 @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
 @org.springframework.data.jpa.repository.Query("select r from WorkflowRun r where r.runId=:id")
 java.util.Optional<WorkflowRun> lockById(@org.springframework.data.repository.query.Param("id") Long id);
}
