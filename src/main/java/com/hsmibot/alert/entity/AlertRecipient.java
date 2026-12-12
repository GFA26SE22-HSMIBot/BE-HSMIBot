package com.hsmibot.alert.entity;

import com.hsmibot.house.entity.HouseMember;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "alert_recipient")
public class AlertRecipient {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "alert_recipient_id") private Long alertRecipientId;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "alert_id") private Alert alert;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "house_member_id") private HouseMember houseMember;
    @Column(name = "delivery_channel") private String deliveryChannel;
    @Column(name = "delivery_order") private Integer deliveryOrder;
    @Column(name = "delivery_status") private String deliveryStatus;
    @Column(name = "sent_at") private LocalDateTime sentAt;
    @Column(name = "delivered_at") private LocalDateTime deliveredAt;
    @Column(name = "read_at") private LocalDateTime readAt;
    @Embedded private AlertLocationSnapshot locationSnapshot;

    @PrePersist
    void captureLocationSnapshot() {
        if (locationSnapshot == null && alert != null) locationSnapshot = AlertLocationSnapshot.from(alert);
    }

    public AlertLocationSnapshot getLocationSnapshot() { return locationSnapshot; }
}
