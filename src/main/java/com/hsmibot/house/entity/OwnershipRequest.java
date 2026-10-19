package com.hsmibot.house.entity;
import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
import java.util.UUID;
@Getter @Setter @NoArgsConstructor @Entity @Table(name="ownership_request")
public class OwnershipRequest {
    @Id private UUID requestId;
    @Column(nullable=false) private Long houseId;
    @Column(nullable=false) private Long fromAccountId;
    @Column(nullable=false) private Long targetMemberId;
    @Column(nullable=false) private String kind;
    @Column(nullable=false) private String status;
    @Column(nullable=false) private Long initiatedByAccountId;
    private Long approvedByAccountId;
    @Column(length=1000) private String reason;
    @Column(length=255) private String evidenceReference;
    @Column(nullable=false) private Instant createdAt;
    @Column(nullable=false) private Instant expiresAt;
    private Instant resolvedAt;
}
