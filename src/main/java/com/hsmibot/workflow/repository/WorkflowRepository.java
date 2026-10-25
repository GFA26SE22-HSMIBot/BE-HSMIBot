package com.hsmibot.workflow.repository;
import com.hsmibot.workflow.entity.*;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.*;

public interface WorkflowRepository extends JpaRepository<Workflow,Long> {
    @EntityGraph(attributePaths = {"house", "createdBy", "updatedBy", "previousWorkflow"})
    @Query("select w from Workflow w where w.house.houseId=:houseId and w.status=com.hsmibot.workflow.entity.WorkflowStatus.ACTIVE and exists (select b.bindingId from HouseWorkflowBinding b where b.houseId=:houseId and b.workflowId=w.workflowId and b.enabled=true and b.memberExecutionEnabled=true)")
    Page<Workflow> memberVisible(@Param("houseId") Long houseId,Pageable page);

    @EntityGraph(attributePaths = {"house", "createdBy", "updatedBy", "previousWorkflow"})
    @Query("""
        select w from Workflow w
        where w.house.houseId = :houseId
          and w.status = com.hsmibot.workflow.entity.WorkflowStatus.ACTIVE
          and exists (select b.bindingId from HouseWorkflowBinding b where b.houseId = :houseId and b.workflowId = w.workflowId and b.enabled = true and b.memberExecutionEnabled = true)
          and (:workflowType is null or upper(w.workflowType) = upper(cast(:workflowType as string)))
          and (:q is null or lower(w.workflowName) like lower(concat('%', cast(:q as string), '%'))
               or lower(coalesce(w.description, '')) like lower(concat('%', cast(:q as string), '%'))
               or lower(w.workflowType) like lower(concat('%', cast(:q as string), '%')))
        """)
    Page<Workflow> searchMemberVisible(@Param("houseId") Long houseId, @Param("workflowType") String workflowType, @Param("q") String q, Pageable page);

    @Query("select count(b)>0 from HouseWorkflowBinding b where b.houseId=:houseId and b.workflowId=:workflowId and b.enabled=true and b.memberExecutionEnabled=true")
    boolean memberCanRead(@Param("houseId") Long houseId,@Param("workflowId") Long workflowId);
    Optional<Workflow> findByHouseHouseIdAndWorkflowId(Long houseId,Long workflowId);
    @EntityGraph(attributePaths = {"house", "createdBy", "updatedBy", "previousWorkflow"})
    Page<Workflow> findByHouseHouseId(Long houseId,Pageable pageable);
    @EntityGraph(attributePaths = {"house", "createdBy", "updatedBy", "previousWorkflow"})
    Page<Workflow> findByHouseHouseIdAndStatus(Long houseId,WorkflowStatus status,Pageable pageable);

    @EntityGraph(attributePaths = {"house", "createdBy", "updatedBy", "previousWorkflow"})
    @Query("""
        select w from Workflow w
        where w.house.houseId = :houseId
          and (:status is null or w.status = :status)
          and (:workflowType is null or upper(w.workflowType) = upper(cast(:workflowType as string)))
          and (:q is null or lower(w.workflowName) like lower(concat('%', cast(:q as string), '%'))
               or lower(coalesce(w.description, '')) like lower(concat('%', cast(:q as string), '%'))
               or lower(w.workflowType) like lower(concat('%', cast(:q as string), '%')))
        """)
    Page<Workflow> searchByHouse(@Param("houseId") Long houseId, @Param("status") WorkflowStatus status, @Param("workflowType") String workflowType, @Param("q") String q, Pageable pageable);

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
