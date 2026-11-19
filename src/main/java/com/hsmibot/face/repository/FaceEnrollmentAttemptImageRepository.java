package com.hsmibot.face.repository;

import com.hsmibot.face.entity.FaceEnrollmentAttemptImage;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface FaceEnrollmentAttemptImageRepository extends JpaRepository<FaceEnrollmentAttemptImage, Long> {
    List<FaceEnrollmentAttemptImage> findByFaceEnrollmentAttemptIdOrderBySourceSlot(Long attemptId);
}
