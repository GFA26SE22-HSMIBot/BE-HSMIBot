package com.hsmibot.mission.repository;

import com.hsmibot.mission.entity.MissionEvent;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface MissionEventRepository extends JpaRepository<MissionEvent, Long> {
    @Query("select count(e) > 0 from MissionEvent e join e.mission mi join mi.robot r join r.house h join HouseMember hm on hm.house = h " +
            "where e.missionEventId = :eventId and hm.account.accountId = :accountId")
    boolean existsAccessible(@Param("eventId") Long eventId, @Param("accountId") Long accountId);
}
