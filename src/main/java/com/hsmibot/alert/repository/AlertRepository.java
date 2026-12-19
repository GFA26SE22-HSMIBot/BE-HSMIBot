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
    java.util.List<Alert> findByLocationStatusOrderByObservationTimestampAscAlertIdAsc(String status, Pageable pageable);
    java.util.Optional<Alert> findByDedupeKey(String dedupeKey);
    java.util.Optional<Alert> findTopByHouseHouseIdAndCooldownKeyAndCreatedAtAfterOrderByCreatedAtDesc(Long houseId, String cooldownKey, LocalDateTime after);
    java.util.Optional<Alert> findByMissionEventMissionEventId(Long missionEventId);

    @Query("""
            select a from Alert a
            where a.house.houseId = :houseId
              and a.category = :category
              and a.correlationKey = :correlationKey
              and a.status = 'OPEN'
              and a.lastDetectedAt >= :since
            order by a.lastDetectedAt desc
            """)
    java.util.List<Alert> findOpenCorrelated(@Param("houseId") Long houseId,
                                             @Param("category") String category,
                                             @Param("correlationKey") String correlationKey,
                                             @Param("since") java.time.Instant since);

    /**
     * Open AI-fire incidents for one robot. Uses cooldown/dedupe prefixes so it works before
     * Alert Engine columns (robot_id/category) are migrated.
     */
    @Query("""
            select a from Alert a
            where a.house.houseId = :houseId
              and a.alertType in ('FIRE', 'FIRE_DETECTED')
              and a.status in ('OPEN', 'ACKNOWLEDGED')
              and a.createdAt >= :since
              and (
                   a.cooldownKey like concat('live-fire:', :robotId, ':%')
                or a.dedupeKey like concat('live-fire-event:', :robotId, ':%')
              )
            order by a.createdAt desc
            """)
    java.util.List<Alert> findOpenFireForRobot(@Param("houseId") Long houseId,
                                               @Param("robotId") String robotId,
                                               @Param("since") java.time.LocalDateTime since);

    @Query("""
            select a from Alert a
            where a.house.houseId = :houseId
              and a.alertType = 'UNKNOWN_PERSON'
              and a.status in ('OPEN', 'ACKNOWLEDGED')
              and a.createdAt >= :since
              and a.robotId = :robotId
            order by a.createdAt desc
            """)
    java.util.List<Alert> findOpenUnknownForRobot(@Param("houseId") Long houseId,
                                                   @Param("robotId") Long robotId,
                                                   @Param("since") java.time.LocalDateTime since);

    @EntityGraph(attributePaths = {"zone.map.house", "missionEvent.mission.robot"})
    @Query("select distinct a from Alert a join AlertRecipient ar on ar.alert = a " +
            "where ar.houseMember.account.accountId = :accountId " +
            "and (:houseId is null or ar.houseMember.house.houseId = :houseId) " +
            "and (:type is null or a.alertType = :type or (:type in ('FIRE', 'FIRE_DETECTED') and a.alertType in ('FIRE', 'FIRE_DETECTED'))"
            + " or (:type in ('GAS', 'GAS_LEAK_SUSPECTED') and a.alertType in ('GAS', 'GAS_LEAK_SUSPECTED'))"
            + " or (:type in ('AIR_QUALITY', 'AIR_QUALITY_WARNING') and a.alertType in ('AIR_QUALITY', 'AIR_QUALITY_WARNING'))) " +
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
            "and (:type is null or a.alertType = :type or (:type in ('FIRE', 'FIRE_DETECTED') and a.alertType in ('FIRE', 'FIRE_DETECTED'))"
            + " or (:type in ('GAS', 'GAS_LEAK_SUSPECTED') and a.alertType in ('GAS', 'GAS_LEAK_SUSPECTED'))"
            + " or (:type in ('AIR_QUALITY', 'AIR_QUALITY_WARNING') and a.alertType in ('AIR_QUALITY', 'AIR_QUALITY_WARNING'))) " +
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
            "and (:type is null or a.alertType = :type or (:type in ('FIRE', 'FIRE_DETECTED') and a.alertType in ('FIRE', 'FIRE_DETECTED'))"
            + " or (:type in ('GAS', 'GAS_LEAK_SUSPECTED') and a.alertType in ('GAS', 'GAS_LEAK_SUSPECTED'))"
            + " or (:type in ('AIR_QUALITY', 'AIR_QUALITY_WARNING') and a.alertType in ('AIR_QUALITY', 'AIR_QUALITY_WARNING'))) " +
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
