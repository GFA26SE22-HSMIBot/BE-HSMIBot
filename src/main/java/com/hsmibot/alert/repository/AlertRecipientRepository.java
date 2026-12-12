package com.hsmibot.alert.repository;

import com.hsmibot.alert.entity.AlertRecipient;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface AlertRecipientRepository extends JpaRepository<AlertRecipient, Long> {
    @Query("select count(ar) from AlertRecipient ar where ar.houseMember.account.accountId = :accountId and ar.readAt is null")
    long countUnreadForAccount(@Param("accountId") Long accountId);
    int countByAlertAlertId(Long alertId);
    Optional<AlertRecipient> findByAlertAlertIdAndHouseMemberAccountAccountId(Long alertId, Long accountId);
    List<AlertRecipient> findByAlertAlertId(Long alertId);
    List<AlertRecipient> findByAlertAlertIdInAndHouseMemberAccountAccountId(Collection<Long> alertIds, Long accountId);

    @EntityGraph(attributePaths = {"alert.zone.map.house", "alert.missionEvent.mission.robot"})
    @Query("select ar from AlertRecipient ar where ar.houseMember.account.accountId = :accountId " +
             "and ar.houseMember.status = com.hsmibot.house.entity.MemberStatus.ACTIVE " +
            "and ar.houseMember.house.status = 'ACTIVE' " +
            "and ar.houseMember.account.systemRole = com.hsmibot.account.entity.SystemRole.USER " +
            "and (ar.houseMember.role = com.hsmibot.house.entity.MemberRole.OWNER " +
            "or exists (select mp.houseMemberId from HouseMemberPermission mp where mp.houseMemberId = ar.houseMember.houseMemberId and mp.historyEnabled = true) " +
            "or (not exists (select mp2.houseMemberId from HouseMemberPermission mp2 where mp2.houseMemberId = ar.houseMember.houseMemberId) " +
            "and exists (select p.houseId from HouseAccessPolicy p where p.houseId = ar.houseMember.house.houseId and p.memberHistoryEnabled = true))) " +
            "and (:houseId is null or ar.houseMember.house.houseId = :houseId) " +
            "and (:status is null or ar.deliveryStatus = :status) " +
            "and (cast(:from as timestamp) is null or coalesce(ar.sentAt, ar.alert.createdAt) >= :from) " +
            "and (cast(:to as timestamp) is null or coalesce(ar.sentAt, ar.alert.createdAt) < :to)")
    Page<AlertRecipient> findHistory(@Param("accountId") Long accountId, @Param("houseId") Long houseId, @Param("status") String status,
                                     @Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                                     Pageable pageable);
    @Modifying
    @Query("update AlertRecipient ar set ar.readAt = :readAt where ar.alertRecipientId = :id")
    int updateReadAt(@Param("id") Long id, @Param("readAt") LocalDateTime readAt);

    @Modifying
    @Query("update AlertRecipient ar set ar.readAt = null where ar.alert.alertId = :alertId and ar.readAt is not null")
    int reopenForRecipients(@Param("alertId") Long alertId);
}
