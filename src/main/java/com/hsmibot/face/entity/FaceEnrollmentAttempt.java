package com.hsmibot.face.entity;

import com.hsmibot.account.entity.Account;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import java.time.Instant;

@Getter @Setter @NoArgsConstructor @Entity
@Table(name = "face_enrollment_attempt")
public class FaceEnrollmentAttempt {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "face_enrollment_attempt_id") private Long faceEnrollmentAttemptId;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "face_profile_id", nullable = false) private FaceProfile profile;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "uploaded_by_account_id", nullable = false) private Account uploadedBy;
    @Column(name = "status", nullable = false, length = 16) private String status;
    @Column(name = "failure_code", length = 64) private String failureCode;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;
}
