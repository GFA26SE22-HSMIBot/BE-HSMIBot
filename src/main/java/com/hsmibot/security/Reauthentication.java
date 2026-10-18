package com.hsmibot.security;
import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
@Getter @Setter @NoArgsConstructor @Entity @Table(name="reauthentication")
public class Reauthentication {
    @Id @Column(length=64) private String tokenHash;
    @Column(nullable=false) private Long accountId;
    @Column(nullable=false) private Instant expiresAt;
    private Instant consumedAt;
}
