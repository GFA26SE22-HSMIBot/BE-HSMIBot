package com.hsmibot.face.live.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import java.time.Instant;

@Getter @Setter @NoArgsConstructor @Entity
@Table(name = "face_visitor_image")
public class FaceVisitorImage {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "face_visitor_image_id") private Long faceVisitorImageId;
    @Column(name = "face_visitor_id", nullable = false) private Long faceVisitorId;
    @Column(name = "source_slot", nullable = false) private int sourceSlot;
    @Column(name = "storage_key", nullable = false, unique = true) private String storageKey;
    @Column(name = "content_type", nullable = false, length = 32) private String contentType;
    @Column(name = "size_bytes", nullable = false) private long sizeBytes;
    @Column(name = "width", nullable = false) private int width;
    @Column(name = "height", nullable = false) private int height;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
}
