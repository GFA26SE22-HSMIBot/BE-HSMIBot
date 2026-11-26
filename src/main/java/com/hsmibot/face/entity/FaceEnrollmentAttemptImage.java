package com.hsmibot.face.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter @Setter @NoArgsConstructor @Entity
@Table(name = "face_enrollment_attempt_image")
public class FaceEnrollmentAttemptImage {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "face_enrollment_attempt_image_id") private Long faceEnrollmentAttemptImageId;
    @Column(name = "face_enrollment_attempt_id", nullable = false) private Long faceEnrollmentAttemptId;
    @Column(name = "source_slot", nullable = false) private int sourceSlot;
    @Column(name = "storage_key", nullable = false, unique = true) private String storageKey;
    @Column(name = "content_type", nullable = false, length = 32) private String contentType;
    @Column(name = "size_bytes", nullable = false) private long sizeBytes;
    @Column(name = "width", nullable = false) private int width;
    @Column(name = "height", nullable = false) private int height;
}
