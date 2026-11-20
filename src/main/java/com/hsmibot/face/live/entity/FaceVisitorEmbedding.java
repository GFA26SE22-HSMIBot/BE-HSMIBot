package com.hsmibot.face.live.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import java.time.Instant;

@Getter @Setter @NoArgsConstructor @Entity
@Table(name = "face_visitor_embedding")
public class FaceVisitorEmbedding {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "face_visitor_embedding_id") private Long faceVisitorEmbeddingId;
    @Column(name = "face_visitor_id", nullable = false) private Long faceVisitorId;
    @Column(name = "source_slot", nullable = false) private int sourceSlot;
    @Column(name = "model_fingerprint", nullable = false, length = 64) private String modelFingerprint;
    @Column(name = "status", nullable = false, length = 16) private String status;
    @Column(name = "vector", length = 2048) private byte[] vector;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
}
