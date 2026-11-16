package com.hsmibot.face.live.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import java.time.Instant;

@Getter @Setter @NoArgsConstructor @Entity
@Table(name = "face_visitor_embedding")
public class FaceVisitorEmbedding {
    @Id @Column(name = "face_visitor_id") private Long faceVisitorId;
    @Column(name = "model_fingerprint", nullable = false, length = 64) private String modelFingerprint;
    @Column(name = "status", nullable = false, length = 16) private String status;
    @Column(name = "vector") private byte[] vector;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
}
