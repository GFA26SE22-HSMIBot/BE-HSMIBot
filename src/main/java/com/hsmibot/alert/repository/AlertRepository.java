package com.hsmibot.alert.repository;
import com.hsmibot.alert.entity.Alert;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.LocalDateTime;

public interface AlertRepository extends JpaRepository<Alert, Long> {
    java.util.Optional<Alert> findByDedupeKey(String dedupeKey);
    java.util.Optional<Alert> findTopByHouseHouseIdAndCooldownKeyAndCreatedAtAfterOrderByCreatedAtDesc(Long houseId, String cooldownKey, LocalDateTime after);
    java.util.Optional<Alert> findByMissionEventMissionEventId(Long missionEventId);

    @EntityGraph(attributePaths = {"zone.map.house", "missionEvent.mission.robot"})
    @Query("select distinct a from Alert a join AlertRecipient ar on ar.alert = a " +
            "where ar.houseMember.account.accountId = :accountId " +
            "and (:houseId is null or ar.houseMember.house.houseId = :houseId) " +
            "and (:type is null or a.alertType = :type) " +
            "and (:severity is null or a.severity = :severity) " +
            "and (:status is null or a.status = :status) " +
            "and (cast(:from as timestamp) is null or a.createdAt >= :from) " +
            "and (cast(:to as timestamp) is null or a.createdAt < :to)")
    Page<Alert> findForAccount(@Param("accountId") Long accountId, @Param("houseId") Long houseId, @Param("type") String type,
                               @Param("severity") String severity, @Param("status") String status,
                               @Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                               Pageable pageable);

    @EntityGraph(attributePaths = {"zone.map.house", "missionEvent.mission.robot"})
    @Query("select distinct a from Alert a join AlertRecipient ar on ar.alert = a " +
            "where ar.houseMember.account.accountId = :accountId " +
            "and (:houseId is null or ar.houseMember.house.houseId = :houseId) " +
            "and (:type is null or a.alertType = :type) " +
            "and (:severity is null or a.severity = :severity) " +
            "and (:status is null or a.status = :status) " +
            "and (cast(:from as timestamp) is null or a.createdAt >= :from) " +
            "and (cast(:to as timestamp) is null or a.createdAt < :to) " +
            "and ar.readAt is null")
    Page<Alert> findUnreadForAccount(@Param("accountId") Long accountId, @Param("houseId") Long houseId, @Param("type") String type,
                                     @Param("severity") String severity, @Param("status") String status,
                                     @Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                                     Pageable pageable);

    @EntityGraph(attributePaths = {"zone.map.house", "missionEvent.mission.robot"})
    @Query("select distinct a from Alert a join AlertRecipient ar on ar.alert = a " +
            "where ar.houseMember.account.accountId = :accountId " +
            "and (:houseId is null or ar.houseMember.house.houseId = :houseId) " +
            "and (:type is null or a.alertType = :type) " +
            "and (:severity is null or a.severity = :severity) " +
            "and (:status is null or a.status = :status) " +
            "and (cast(:from as timestamp) is null or a.createdAt >= :from) " +
            "and (cast(:to as timestamp) is null or a.createdAt < :to) " +
            "and ar.readAt is not null")
    Page<Alert> findReadForAccount(@Param("accountId") Long accountId, @Param("houseId") Long houseId, @Param("type") String type,
                                   @Param("severity") String severity, @Param("status") String status,
                                   @Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                                   Pageable pageable);

    @EntityGraph(attributePaths = {"zone.map.house", "missionEvent.mission.robot"})
    @Query("select a from Alert a join AlertRecipient ar on ar.alert = a " +
            "where a.alertId = :alertId and ar.houseMember.account.accountId = :accountId")
    java.util.Optional<Alert> findAccessible(@Param("alertId") Long alertId, @Param("accountId") Long accountId);
}
