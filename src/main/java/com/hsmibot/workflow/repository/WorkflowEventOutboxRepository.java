package com.hsmibot.workflow.repository;
import com.hsmibot.workflow.entity.WorkflowEventOutbox;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.*;
public interface WorkflowEventOutboxRepository extends JpaRepository<WorkflowEventOutbox,Long> {
    List<WorkflowEventOutbox> findTop100ByStatusOrderByOutboxIdAsc(String status);
    List<WorkflowEventOutbox> findByHouseIdAndOutboxIdGreaterThanOrderByOutboxIdAsc(Long houseId, Long after);
}
