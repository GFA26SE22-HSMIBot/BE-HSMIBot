package com.hsmibot.mission.repository;

import com.hsmibot.mission.entity.MissionEvent;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface MissionEventRepository extends JpaRepository<MissionEvent, Long> {
    @Query("select count(e) > 0 from MissionEvent e where e.missionEventId = :eventId and (exists (select hm1 from HouseMember hm1 where hm1.house = e.mission.robot.house and hm1.account.accountId = :accountId and hm1.status = com.hsmibot.house.entity.MemberStatus.ACTIVE) or exists (select hm2 from HouseMember hm2 where hm2.house = e.robot.house and hm2.account.accountId = :accountId and hm2.status = com.hsmibot.house.entity.MemberStatus.ACTIVE))")
    boolean existsAccessible(@Param("eventId") Long eventId, @Param("accountId") Long accountId);
    java.util.Optional<MissionEvent> findByIdempotencyKey(String idempotencyKey);
    @Query("select e from MissionEvent e where (e.mission.robot.house.houseId=:houseId or e.robot.house.houseId=:houseId) and (:eventType is null or e.eventType=:eventType) and (:from is null or e.occurredAt>=:from) and (:to is null or e.occurredAt<:to)")
    org.springframework.data.domain.Page<MissionEvent> search(@Param("houseId") Long houseId, @Param("eventType") String eventType, @Param("from") java.time.LocalDateTime from, @Param("to") java.time.LocalDateTime to, org.springframework.data.domain.Pageable page);
}
