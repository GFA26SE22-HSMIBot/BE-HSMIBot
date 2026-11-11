package com.hsmibot.media.repository;

import com.hsmibot.media.entity.CaptureRequest;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import java.util.*;

public interface CaptureRequestRepository extends JpaRepository<CaptureRequest,UUID> {
    org.springframework.data.domain.Page<CaptureRequest> findByHouseHouseIdAndRobotRobotIdOrderByCreatedAtDescRequestIdDesc(
        Long house,Long robot,org.springframework.data.domain.Pageable page);

    @Query(value = "select c from CaptureRequest c left join Media m on m.captureRequest = c "
         + "where c.house.houseId = :house and c.robot.robotId = :robot "
         + "and (cast(:mode as string) is null or c.mode = :mode) "
         + "and (cast(:status as string) is null or (:status = 'AVAILABLE' and m.uploadStatus = 'AVAILABLE') or (:status = 'LOCAL_READY' and c.status = 'LOCAL_READY' and (m.uploadStatus is null or m.uploadStatus <> 'AVAILABLE')) or (c.status = :status)) "
         + "and (cast(:from as timestamp) is null or c.createdAt >= :from) "
         + "and (cast(:to as timestamp) is null or c.createdAt <= :to) "
         + "and (cast(:search as string) is null or lower(cast(c.requestId as string)) like concat('%', lower(cast(:search as string)), '%') "
         + "    or lower(c.errorCode) like concat('%', lower(cast(:search as string)), '%') "
         + "    or lower(c.mode) like concat('%', lower(cast(:search as string)), '%') "
         + "    or lower(c.origin) like concat('%', lower(cast(:search as string)), '%') "
         + "    or (m.fileName is not null and lower(m.fileName) like concat('%', lower(cast(:search as string)), '%'))) "
         + "order by c.createdAt desc, c.requestId desc",
         countQuery = "select count(c) from CaptureRequest c left join Media m on m.captureRequest = c "
         + "where c.house.houseId = :house and c.robot.robotId = :robot "
         + "and (cast(:mode as string) is null or c.mode = :mode) "
         + "and (cast(:status as string) is null or (:status = 'AVAILABLE' and m.uploadStatus = 'AVAILABLE') or (:status = 'LOCAL_READY' and c.status = 'LOCAL_READY' and (m.uploadStatus is null or m.uploadStatus <> 'AVAILABLE')) or (c.status = :status)) "
         + "and (cast(:from as timestamp) is null or c.createdAt >= :from) "
         + "and (cast(:to as timestamp) is null or c.createdAt <= :to) "
         + "and (cast(:search as string) is null or lower(cast(c.requestId as string)) like concat('%', lower(cast(:search as string)), '%') "
         + "    or lower(c.errorCode) like concat('%', lower(cast(:search as string)), '%') "
         + "    or lower(c.mode) like concat('%', lower(cast(:search as string)), '%') "
         + "    or lower(c.origin) like concat('%', lower(cast(:search as string)), '%') "
         + "    or (m.fileName is not null and lower(m.fileName) like concat('%', lower(cast(:search as string)), '%')))")
    org.springframework.data.domain.Page<CaptureRequest> search(
        @Param("house") Long house,
        @Param("robot") Long robot,
        @Param("mode") String mode,
        @Param("status") String status,
        @Param("from") java.time.LocalDateTime from,
        @Param("to") java.time.LocalDateTime to,
        @Param("search") String search,
        org.springframework.data.domain.Pageable page);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from CaptureRequest c where c.requestId=:id")
    Optional<CaptureRequest> lock(@Param("id") UUID id);

    @Query("select c from CaptureRequest c where c.robot.robotId=:robot and c.house.houseId=:house and c.status in ('QUEUED','CAPTURING','LOCAL_READY') and (c.status <> 'QUEUED' or c.queueExpiresAt is null or c.queueExpiresAt > :now) and exists (select m.mediaId from Media m where m.captureRequest=c and m.uploadStatus not in ('AVAILABLE','DELETED','MISSING')) order by c.createdAt,c.requestId")
    List<CaptureRequest> pending(@Param("robot") Long robot,@Param("house") Long house,@Param("now") java.time.LocalDateTime now,org.springframework.data.domain.Pageable page);

    @Query("select c.requestId from CaptureRequest c where c.status='QUEUED' and c.queueExpiresAt <= :now order by c.queueExpiresAt,c.requestId")
    List<UUID> expiredQueued(@Param("now") java.time.LocalDateTime now,org.springframework.data.domain.Pageable page);
}
