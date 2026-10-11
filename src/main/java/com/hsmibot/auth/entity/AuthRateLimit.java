package com.hsmibot.auth.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

@Entity @Table(name = "auth_rate_limit") @Getter @Setter @NoArgsConstructor
public class AuthRateLimit {
    @Id @Column(name = "bucket_key", length = 64) private String bucketKey;
    @Column(name = "window_started_at", nullable = false) private Instant windowStartedAt;
    @Column(nullable = false) private int attempts;
}
