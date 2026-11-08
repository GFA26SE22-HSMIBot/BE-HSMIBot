package com.hsmibot.mission.repository;

import com.hsmibot.mission.entity.MissionEvent;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.criteria.JoinType;

public interface MissionEventRepository extends JpaRepository<MissionEvent, Long>, JpaSpecificationExecutor<MissionEvent> {
    @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from MissionEvent e where e.missionEventId = :id")
    java.util.Optional<MissionEvent> lockById(@Param("id") Long id);
    @Query("select count(e) > 0 from MissionEvent e where e.missionEventId = :eventId and (exists (select hm1 from HouseMember hm1 where hm1.house = e.mission.robot.house and hm1.account.accountId = :accountId and hm1.status = com.hsmibot.house.entity.MemberStatus.ACTIVE) or exists (select hm2 from HouseMember hm2 where hm2.house = e.robot.house and hm2.account.accountId = :accountId and hm2.status = com.hsmibot.house.entity.MemberStatus.ACTIVE))")
    boolean existsAccessible(@Param("eventId") Long eventId, @Param("accountId") Long accountId);
    java.util.Optional<MissionEvent> findByIdempotencyKey(String idempotencyKey);
    default org.springframework.data.domain.Page<MissionEvent> search(Long houseId, String eventType,
            java.time.LocalDateTime from, java.time.LocalDateTime to, org.springframework.data.domain.Pageable page) {
        return findAll((root, query, cb) -> {
            var mission = root.join("mission", JoinType.LEFT);
            var missionRobot = mission.join("robot", JoinType.LEFT);
            var missionHouse = missionRobot.join("house", JoinType.LEFT);
            var eventRobot = root.join("robot", JoinType.LEFT);
            var eventHouse = eventRobot.join("house", JoinType.LEFT);
            var house = cb.or(
                    cb.equal(missionHouse.get("houseId"), houseId),
                    cb.equal(eventHouse.get("houseId"), houseId));
            var predicates = new java.util.ArrayList<jakarta.persistence.criteria.Predicate>();
            predicates.add(house);
            if (eventType != null) predicates.add(cb.equal(root.get("eventType"), eventType));
            if (from != null) predicates.add(cb.greaterThanOrEqualTo(root.get("occurredAt"), from));
            if (to != null) predicates.add(cb.lessThan(root.get("occurredAt"), to));
            return cb.and(predicates.toArray(jakarta.persistence.criteria.Predicate[]::new));
        }, page);
    }
}
