package com.hsmibot.face.repository;
import com.hsmibot.face.entity.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.*;
import jakarta.persistence.LockModeType;
import java.util.*;
public interface FaceImageRepository extends JpaRepository<FaceImage,Long> {
List<FaceImage> findByProfileFaceProfileIdAndStatusOrderByImageId(Long profile, ImageStatus status);
long countByProfileFaceProfileIdAndStatus(Long profile, ImageStatus status);
Optional<FaceImage> findByProfileFaceProfileIdAndImageId(Long profile, Long image);
boolean existsByStorageKey(String key);
}
