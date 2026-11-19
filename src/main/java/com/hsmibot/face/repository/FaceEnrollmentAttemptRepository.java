package com.hsmibot.face.repository;

import com.hsmibot.face.entity.FaceEnrollmentAttempt;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface FaceEnrollmentAttemptRepository extends JpaRepository<FaceEnrollmentAttempt, Long> {
    List<FaceEnrollmentAttempt> findTop10ByStatusOrderByCreatedAtAsc(String status);
    List<FaceEnrollmentAttempt> findByProfileFaceProfileIdAndStatus(Long profileId, String status);
    Optional<FaceEnrollmentAttempt> findTopByProfileFaceProfileIdOrderByCreatedAtDesc(Long profileId);
}
