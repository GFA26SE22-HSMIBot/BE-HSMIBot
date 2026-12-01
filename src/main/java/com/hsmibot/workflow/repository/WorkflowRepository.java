package com.hsmibot.workflow.repository;
import com.hsmibot.workflow.entity.*;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.*;

public interface WorkflowRepository extends JpaRepository<Workflow,Long> {
    String USER_VISIBLE = "(w.workflowType is null or (w.workflowType<>'SYSTEM_DIRECT_GOAL' and w.workflowType<>'SYSTEM_RECOVERY_DOCK' and w.workflowType<>'SYSTEM_VOICE_TTS' and w.workflowType<>'SYSTEM_VOICE_COMMAND'))";
    @Query("select w from Workflow w where w.house.houseId=:houseId and w.status=com.hsmibot.workflow.entity.WorkflowStatus.ACTIVE and "+USER_VISIBLE)
    Page<Workflow> memberVisible(@Param("houseId") Long houseId,Pageable page);
    @Query("select count(w)>0 from Workflow w where w.house.houseId=:houseId and w.workflowId=:workflowId and w.status=com.hsmibot.workflow.entity.WorkflowStatus.ACTIVE and "+USER_VISIBLE)
    boolean memberCanRead(@Param("houseId") Long houseId,@Param("workflowId") Long workflowId);
    @Query("select w from Workflow w where w.house.houseId=:houseId and "+USER_VISIBLE)
    Page<Workflow> userVisible(@Param("houseId") Long houseId,Pageable page);
    @Query("select w from Workflow w where w.house.houseId=:houseId and w.status=:status and "+USER_VISIBLE)
    Page<Workflow> userVisible(@Param("houseId") Long houseId,@Param("status") WorkflowStatus status,Pageable page);
    Optional<Workflow> findFirstByHouseHouseIdAndWorkflowTypeOrderByWorkflowIdAsc(Long houseId,String workflowType);
    Optional<Workflow> findByHouseHouseIdAndWorkflowId(Long houseId,Long workflowId);
    Page<Workflow> findByHouseHouseId(Long houseId,Pageable pageable);
    Page<Workflow> findByHouseHouseIdAndStatus(Long houseId,WorkflowStatus status,Pageable pageable);
    List<Workflow> findByHouseHouseIdAndWorkflowKeyOrderByVersionNo(Long houseId,UUID key);
    Optional<Workflow> findByHouseHouseIdAndWorkflowKeyAndStatus(Long houseId,UUID key,WorkflowStatus status);
    boolean existsByPreviousWorkflowWorkflowId(Long workflowId);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from Workflow w where w.house.houseId=:houseId and w.workflowId=:workflowId")
    Optional<Workflow> lock(@Param("houseId") Long houseId,@Param("workflowId") Long workflowId);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from Workflow w where w.house.houseId=:houseId and w.workflowKey=:key order by w.versionNo")
    List<Workflow> lockLineage(@Param("houseId") Long houseId,@Param("key") UUID key);
}
