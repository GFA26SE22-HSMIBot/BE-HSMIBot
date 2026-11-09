package com.hsmibot.media.repository;

import com.hsmibot.media.entity.CaptureRequest;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import java.util.*;

public interface CaptureRequestRepository extends JpaRepository<CaptureRequest,UUID> {
    org.springframework.data.domain.Page<CaptureRequest> findByHouseHouseIdAndRobotRobotIdOrderByCreatedAtDescRequestIdDesc(
        Long house,Long robot,org.springframework.data.domain.Pageable page);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from CaptureRequest c where c.requestId=:id")
    Optional<CaptureRequest> lock(@Param("id") UUID id);

    @Query("select c from CaptureRequest c where c.robot.robotId=:robot and c.house.houseId=:house and c.status in ('QUEUED','CAPTURING','LOCAL_READY') and exists (select m.mediaId from Media m where m.captureRequest=c and m.uploadStatus not in ('AVAILABLE','DELETED','MISSING')) order by c.createdAt,c.requestId")
    List<CaptureRequest> pending(@Param("robot") Long robot,@Param("house") Long house,org.springframework.data.domain.Pageable page);
}
