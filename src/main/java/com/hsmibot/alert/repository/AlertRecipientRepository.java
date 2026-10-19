package com.hsmibot.alert.repository;

import com.hsmibot.alert.entity.AlertRecipient;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Optional;

public interface AlertRecipientRepository extends JpaRepository<AlertRecipient, Long> {
    @Query("select count(ar) from AlertRecipient ar where ar.houseMember.account.accountId = :accountId and ar.readAt is null")
    long countUnreadForAccount(@Param("accountId") Long accountId);
    int countByAlertAlertId(Long alertId);
    Optional<AlertRecipient> findByAlertAlertIdAndHouseMemberAccountAccountId(Long alertId, Long accountId);
    @Query("select ar from AlertRecipient ar where ar.houseMember.account.accountId = :accountId " +
            "and (:status is null or ar.deliveryStatus = :status) " +
            "and (:from is null or coalesce(ar.sentAt, ar.alert.createdAt) >= :from) " +
            "and (:to is null or coalesce(ar.sentAt, ar.alert.createdAt) < :to)")
    Page<AlertRecipient> findHistory(@Param("accountId") Long accountId, @Param("status") String status,
                                     @Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                                     Pageable pageable);
    @Modifying
    @Query("update AlertRecipient ar set ar.readAt = :readAt where ar.alertRecipientId = :id")
    int updateReadAt(@Param("id") Long id, @Param("readAt") LocalDateTime readAt);
}
