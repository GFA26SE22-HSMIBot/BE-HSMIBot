package com.hsmibot.push.entity;

import com.hsmibot.alert.entity.AlertRecipient;
import jakarta.persistence.*;
import lombok.Getter; import lombok.NoArgsConstructor; import lombok.Setter;
import java.time.LocalDateTime;

@Getter @Setter @NoArgsConstructor @Entity @Table(name="push_delivery")
public class PushDelivery {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) @Column(name="delivery_id") private Long deliveryId;
    @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="alert_recipient_id") private AlertRecipient alertRecipient;
    @ManyToOne(fetch=FetchType.LAZY,optional=false) @JoinColumn(name="subscription_id") private WebPushSubscription subscription;
    @Column(name="dedupe_key",nullable=false,unique=true,length=300) private String dedupeKey;
    @Column(nullable=false,columnDefinition="text") private String payload;
    @Column(nullable=false,length=32) private String status="PENDING";
    @Column(nullable=false) private int attempts;
    @Column(name="next_attempt_at",nullable=false) private LocalDateTime nextAttemptAt;
    @Column(name="sent_at") private LocalDateTime sentAt;
    @Column(name="last_error",length=2000) private String lastError;
    @Column(name="created_at",nullable=false) private LocalDateTime createdAt;
}
