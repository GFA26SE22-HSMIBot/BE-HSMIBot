package com.hsmibot.push.entity;

import com.hsmibot.account.entity.Account;
import jakarta.persistence.*;
import lombok.Getter; import lombok.NoArgsConstructor; import lombok.Setter;
import java.time.LocalDateTime;

@Getter @Setter @NoArgsConstructor @Entity @Table(name="web_push_subscription")
public class WebPushSubscription {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) @Column(name="subscription_id") private Long subscriptionId;
    @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="account_id") private Account account;
    @Column(nullable=false,columnDefinition="text") private String endpoint;
    @Column(name="p256dh_key",nullable=false,columnDefinition="text") private String p256dhKey;
    @Column(name="auth_key",nullable=false,columnDefinition="text") private String authKey;
    @Column(nullable=false) private boolean enabled=true;
    @Column(name="created_at",nullable=false) private LocalDateTime createdAt;
    @Column(name="last_seen_at",nullable=false) private LocalDateTime lastSeenAt;
}
