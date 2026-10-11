package com.hsmibot.auth.entity;

import com.hsmibot.account.entity.Account;
import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

@Entity
@Table(name = "account_identity", uniqueConstraints = {
    @UniqueConstraint(name = "uk_identity_subject", columnNames = {"provider", "provider_subject"}),
    @UniqueConstraint(name = "uk_identity_account", columnNames = {"account_id", "provider"})})
@Getter @Setter @NoArgsConstructor
public class AccountIdentity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "account_id", nullable = false)
    private Account account;
    @Column(nullable = false, length = 20) private String provider;
    @Column(name = "provider_subject", nullable = false) private String providerSubject;
    @Column(name = "provider_email", nullable = false) private String providerEmail;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
}
