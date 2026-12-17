package com.hsmibot.mission.repository;

import com.hsmibot.mission.entity.Mission;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.List;

public interface MissionRepository extends JpaRepository<Mission, Long>, JpaSpecificationExecutor<Mission>, MissionRepositoryCustom {
    interface Timing {
        LocalDateTime getStartedAt();
        LocalDateTime getCompletedAt();
    }

    @Query("""
        select m.startedAt as startedAt, m.completedAt as completedAt
        from Mission m
        where m.robot.robotId=:robotId and m.workflow.workflowId=:workflowId
          and m.status='COMPLETED' and m.startedAt is not null and m.completedAt > m.startedAt
        order by m.completedAt desc, m.missionId desc
        """)
    List<Timing> recentTimings(@Param("robotId") Long robotId, @Param("workflowId") Long workflowId, Pageable page);

    @Query("select m from Mission m join fetch m.robot r join fetch r.house h left join fetch m.requestedBy where m.missionId=:id")
    Optional<Mission> findWithHouse(@Param("id") Long id);
    @Query("select new com.hsmibot.mission.repository.MissionExecutionHeader(m.missionId, r.house.houseId, m.status, m.contextJson) from Mission m join m.robot r where m.missionId=:id")
    Optional<MissionExecutionHeader> findExecutionHeader(@Param("id") Long id);
    Optional<Mission> findByRobotRobotIdAndRequestedByAccountIdAndRequestKey(Long robotId,Long accountId,String requestKey);
    boolean existsByRobotRobotIdAndStatusIn(Long robotId,java.util.Collection<String> statuses);
    Optional<Mission> findFirstByRobotRobotIdAndStatusOrderByCreatedAtAscMissionIdAsc(Long robotId,String status);
    Optional<Mission> findFirstByRobotRobotIdAndWorkflowWorkflowTypeOrderByMissionIdDesc(Long robotId,String workflowType);
    Optional<Mission> findFirstByRobotRobotIdAndStatusInOrderByCreatedAtAscMissionIdAsc(Long robotId,java.util.Collection<String> statuses);
    @Query("""
            select m from Mission m
            where m.robot.robotId = :robotId and m.startedAt <= :at
              and (m.completedAt >= :at or (m.completedAt is null and m.status in :executing))
            order by m.startedAt desc, m.missionId desc
            """)
    List<Mission> atCapture(@Param("robotId") Long robotId, @Param("at") LocalDateTime at,
                            @Param("executing") List<String> executing, Pageable page);
    @Query("select m.robot.house.houseId from Mission m where m.missionId=:id")
    Optional<Long> houseId(@Param("id") Long id);
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Mission m where m.missionId=:id")
    Optional<Mission> lock(@Param("id") Long id);
    @Query("select m from Mission m where m.missionId=:id and m.robot.house.houseId=:houseId")
    Optional<Mission> findInHouse(@Param("id") Long id, @Param("houseId") Long houseId);
    default Page<Mission> search(Long houseId, String status, Long robotId,
                                 LocalDateTime from, LocalDateTime to, Pageable page) {
        return findAll((root, query, cb) -> {
            var predicates = new java.util.ArrayList<jakarta.persistence.criteria.Predicate>();
            predicates.add(cb.equal(root.get("robot").get("house").get("houseId"), houseId));
            if (status != null) predicates.add(cb.equal(root.get("status"), status));
            if (robotId != null) predicates.add(cb.equal(root.get("robot").get("robotId"), robotId));
            if (from != null) predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), from));
            if (to != null) predicates.add(cb.lessThan(root.get("createdAt"), to));
            return cb.and(predicates.toArray(jakarta.persistence.criteria.Predicate[]::new));
        }, page);
    }
}
