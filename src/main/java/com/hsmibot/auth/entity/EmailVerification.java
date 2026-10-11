package com.hsmibot.auth.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

@Entity @Table(name = "email_verification") @Getter @Setter @NoArgsConstructor
public class EmailVerification {
    @Id @Column(name = "account_id") private Long accountId;
    @Column(name = "otp_hash", nullable = false, length = 64) private String otpHash;
    @Column(name = "expires_at", nullable = false) private Instant expiresAt;
    @Column(name = "consumed_at") private Instant consumedAt;
    @Column(name = "failed_attempts", nullable = false) private int failedAttempts;
    @Column(name = "last_sent_at", nullable = false) private Instant lastSentAt;
}
