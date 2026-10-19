package com.hsmibot.workflow.repository;
import com.hsmibot.workflow.entity.WorkflowRunHistory;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.JpaRepository;
public interface WorkflowRunHistoryRepository extends JpaRepository<WorkflowRunHistory,Long> {
    Page<WorkflowRunHistory> findByWorkflowRunIdAndHouseIdOrderByOccurredAtDesc(Long runId, Long houseId, Pageable page);
}
