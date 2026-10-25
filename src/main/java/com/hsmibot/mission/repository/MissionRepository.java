package com.hsmibot.mission.repository;

import com.hsmibot.mission.entity.Mission;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.time.LocalDateTime;
import java.util.Optional;

public interface MissionRepository extends JpaRepository<Mission, Long>, JpaSpecificationExecutor<Mission> {
    @Override
    @EntityGraph(attributePaths = {"robot", "robot.house"})
    Page<Mission> findAll(Specification<Mission> spec, Pageable pageable);

    @Override
    @EntityGraph(attributePaths = {"robot", "robot.house"})
    Optional<Mission> findById(Long id);

    Optional<Mission> findByRobotRobotIdAndRequestedByAccountIdAndRequestKey(Long robotId,Long accountId,String requestKey);
    boolean existsByRobotRobotIdAndStatusIn(Long robotId,java.util.Collection<String> statuses);
    @Query("select m.robot.house.houseId from Mission m where m.missionId=:id")
    Optional<Long> houseId(@Param("id") Long id);
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Mission m where m.missionId=:id")
    Optional<Mission> lock(@Param("id") Long id);
    @Query("select m from Mission m where m.missionId=:id and m.robot.house.houseId=:houseId")
    Optional<Mission> findInHouse(@Param("id") Long id, @Param("houseId") Long houseId);
    default Page<Mission> search(Long houseId, String status, Long robotId,
                                 LocalDateTime from, LocalDateTime to, Pageable page) {
        return search(houseId, status, null, robotId, from, to, page);
    }
    default Page<Mission> search(Long houseId, String status, String search, Long robotId,
                                 LocalDateTime from, LocalDateTime to, Pageable page) {
        return findAll((root, query, cb) -> {
            var predicates = new java.util.ArrayList<jakarta.persistence.criteria.Predicate>();
            predicates.add(cb.equal(root.get("robot").get("house").get("houseId"), houseId));
            if (status != null && !status.isBlank()) {
                var statuses = java.util.Arrays.stream(status.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .map(String::toUpperCase)
                    .toList();
                if (statuses.size() == 1) {
                    predicates.add(cb.equal(root.get("status"), statuses.getFirst()));
                } else if (!statuses.isEmpty()) {
                    predicates.add(root.get("status").in(statuses));
                }
            }
            if (search != null && !search.isBlank()) {
                String pattern = "%" + search.trim().toLowerCase() + "%";
                predicates.add(cb.or(
                    cb.like(cb.lower(cb.coalesce(root.get("missionName"), "")), pattern),
                    cb.like(cb.lower(cb.coalesce(root.get("missionType"), "")), pattern)
                ));
            }
            if (robotId != null) predicates.add(cb.equal(root.get("robot").get("robotId"), robotId));
            if (from != null) predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), from));
            if (to != null) predicates.add(cb.lessThan(root.get("createdAt"), to));
            return cb.and(predicates.toArray(jakarta.persistence.criteria.Predicate[]::new));
        }, page);
    }
}
