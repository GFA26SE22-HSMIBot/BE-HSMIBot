package com.hsmibot.media.repository;

import com.hsmibot.media.entity.Media;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MediaRepository extends JpaRepository<Media, Long> {
    java.util.Optional<Media> findByCaptureRequestRequestId(java.util.UUID requestId);
    List<Media> findByCaptureRequestIn(java.util.Collection<com.hsmibot.media.entity.CaptureRequest> requests);
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Media m where m.mediaId = :id")
    Optional<Media> lockById(@Param("id") Long id);
    List<Media> findByAlertAlertId(Long alertId);
    List<Media> findByMissionEventMissionEventId(Long missionEventId);
    @Query("select m from Media m join m.missionEvent e join e.mission mi join mi.robot r join r.house h join HouseMember hm on hm.house = h " +
            "where m.missionEvent.missionEventId = :eventId and hm.account.accountId = :accountId")
    List<Media> findByEventForAccount(@Param("eventId") Long eventId, @Param("accountId") Long accountId);
    boolean existsByAlertAlertIdAndFilePath(Long alertId, String filePath);
    boolean existsByMissionEventMissionEventIdAndFilePath(Long eventId, String filePath);
    /** Expired automatic Robot evidence still in Storage; never-tried rows first so one failing object cannot starve the rest. */
    @Query("select m.mediaId from Media m where m.storageProvider='LOCAL_VPS' and m.mediaSource='ROBOT_EVENT' and m.pinned=false and m.uploadStatus='AVAILABLE'"
            + " and m.objectKey is not null and m.expiresAt<=:now"
            + " and exists (select o.operationId from MediaStorageOperation o where o.mediaId=m.mediaId"
            + " and o.operationType='UPLOAD' and o.status='FINALIZED' and o.accountingStatus='APPLIED')"
            + " and not exists (select ae.media.mediaId from AlertEvidence ae where ae.media=m)"
            + " order by m.cleanupAttemptedAt asc nulls first, m.expiresAt asc, m.mediaId asc")
    List<Long> retentionDue(@Param("now") java.time.LocalDateTime now, org.springframework.data.domain.Pageable page);
}
