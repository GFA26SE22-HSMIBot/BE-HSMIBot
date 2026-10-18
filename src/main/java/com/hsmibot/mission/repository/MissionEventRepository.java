package com.hsmibot.mission.repository;

import com.hsmibot.mission.entity.MissionEvent;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface MissionEventRepository extends JpaRepository<MissionEvent, Long>, JpaSpecificationExecutor<MissionEvent> {
    @Query("select count(e) > 0 from MissionEvent e join e.mission mi join mi.robot r join r.house h join HouseMember hm on hm.house = h " +
            "where e.missionEventId = :eventId and hm.account.accountId = :accountId and hm.status = com.hsmibot.house.entity.MemberStatus.ACTIVE")
    boolean existsAccessible(@Param("eventId") Long eventId, @Param("accountId") Long accountId);
    java.util.Optional<MissionEvent> findByIdempotencyKey(String idempotencyKey);
    default org.springframework.data.domain.Page<MissionEvent> search(Long houseId, String eventType,
            java.time.LocalDateTime from, java.time.LocalDateTime to, org.springframework.data.domain.Pageable page) {
        return findAll((root, query, cb) -> {
            var predicates = new java.util.ArrayList<jakarta.persistence.criteria.Predicate>();
            predicates.add(cb.equal(root.get("mission").get("robot").get("house").get("houseId"), houseId));
            if (eventType != null) predicates.add(cb.equal(root.get("eventType"), eventType));
            if (from != null) predicates.add(cb.greaterThanOrEqualTo(root.get("occurredAt"), from));
            if (to != null) predicates.add(cb.lessThan(root.get("occurredAt"), to));
            return cb.and(predicates.toArray(jakarta.persistence.criteria.Predicate[]::new));
        }, page);
    }
}
