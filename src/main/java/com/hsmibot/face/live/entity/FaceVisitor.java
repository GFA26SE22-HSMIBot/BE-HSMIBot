package com.hsmibot.face.live.entity;

import com.hsmibot.account.entity.Account;
import com.hsmibot.house.entity.House;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import java.time.Instant;

@Getter @Setter @NoArgsConstructor @Entity
@Table(name = "face_visitor")
public class FaceVisitor {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "face_visitor_id") private Long faceVisitorId;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "house_id", nullable = false) private House house;
    @Column(name = "display_name", nullable = false, length = 120) private String displayName;
    @Column(name = "status", nullable = false, length = 16) private String status;
    @Column(name = "valid_until") private Instant validUntil;
    @Column(name = "storage_key", nullable = false, unique = true) private String storageKey;
    @Column(name = "content_type", nullable = false, length = 32) private String contentType;
    @Column(name = "size_bytes", nullable = false) private long sizeBytes;
    @Column(name = "width", nullable = false) private int width;
    @Column(name = "height", nullable = false) private int height;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "created_by_account_id", nullable = false) private Account createdBy;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;
    @Column(name = "revoked_at") private Instant revokedAt;

    public boolean currentlyValid(Instant now) {
        return "ACTIVE".equals(status) && (validUntil == null || validUntil.isAfter(now));
    }
}
