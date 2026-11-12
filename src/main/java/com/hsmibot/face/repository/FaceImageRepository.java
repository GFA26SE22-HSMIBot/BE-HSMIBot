package com.hsmibot.face.repository;
import com.hsmibot.face.entity.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.*;
import jakarta.persistence.LockModeType;
import java.util.*;
public interface FaceImageRepository extends JpaRepository<FaceImage,Long> {
List<FaceImage> findByProfileFaceProfileId(Long profile);
List<FaceImage> findByProfileFaceProfileIdAndStatusOrderByImageId(Long profile, ImageStatus status);
long countByProfileFaceProfileIdAndStatus(Long profile, ImageStatus status);
Optional<FaceImage> findByProfileFaceProfileIdAndImageId(Long profile, Long image);
boolean existsByStorageKey(String key);
/** Recognition gallery: AVAILABLE images of ACTIVE profiles whose member is still ACTIVE in the House. */
@Query("select i from FaceImage i join fetch i.profile p join fetch p.houseMember m where m.house.houseId=:house"
 +" and p.status=com.hsmibot.face.entity.FaceStatus.ACTIVE and m.status=com.hsmibot.house.entity.MemberStatus.ACTIVE"
 +" and i.status=com.hsmibot.face.entity.ImageStatus.AVAILABLE order by i.imageId")
List<FaceImage> galleryImages(@Param("house") Long houseId);
}
