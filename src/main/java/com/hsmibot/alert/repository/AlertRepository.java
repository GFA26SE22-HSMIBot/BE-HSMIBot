package com.hsmibot.alert.repository;

import com.hsmibot.alert.entity.Alert;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;

public interface AlertRepository extends JpaRepository<Alert, Long> {
    java.util.Optional<Alert> findByDedupeKey(String dedupeKey);
    java.util.Optional<Alert> findTopByHouseHouseIdAndCooldownKeyAndCreatedAtAfterOrderByCreatedAtDesc(Long houseId, String cooldownKey, LocalDateTime after);
    java.util.Optional<Alert> findByMissionEventMissionEventId(Long missionEventId);
    @Query("select distinct a from Alert a join AlertRecipient ar on ar.alert = a " +
            "where ar.houseMember.account.accountId = :accountId " +
            "and (:type is null or a.alertType = :type) " +
            "and (:severity is null or a.severity = :severity) " +
            "and (:status is null or a.status = :status) " +
            "and (:from is null or a.createdAt >= :from) " +
            "and (:to is null or a.createdAt < :to) " +
            "and (:unread is null or (:unread = true and ar.readAt is null) or (:unread = false and ar.readAt is not null))")
    Page<Alert> findForAccount(@Param("accountId") Long accountId, @Param("type") String type,
                               @Param("severity") String severity, @Param("status") String status,
                               @Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                               @Param("unread") Boolean unread, Pageable pageable);

    @Query("select a from Alert a join AlertRecipient ar on ar.alert = a " +
            "where a.alertId = :alertId and ar.houseMember.account.accountId = :accountId")
    java.util.Optional<Alert> findAccessible(@Param("alertId") Long alertId, @Param("accountId") Long accountId);
}
