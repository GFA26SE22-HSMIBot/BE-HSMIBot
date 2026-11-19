package com.hsmibot.face.live.repository;

import com.hsmibot.face.live.entity.FaceVisitor;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface FaceVisitorRepository extends JpaRepository<FaceVisitor, Long> {
    List<FaceVisitor> findByHouseHouseIdOrderByCreatedAtDesc(Long houseId);

    @Query("select v from FaceVisitor v where v.house.houseId = :house and v.status = 'ACTIVE'"
            + " and (v.validUntil is null or v.validUntil > :now) order by v.faceVisitorId")
    List<FaceVisitor> activeForHouse(@Param("house") Long houseId, @Param("now") Instant now);

    Optional<FaceVisitor> findByFaceVisitorIdAndHouseHouseId(Long visitorId, Long houseId);
    List<FaceVisitor> findByStatusOrderByUpdatedAtAsc(String status);
}
