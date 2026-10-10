package com.hsmibot.alert.api;

import com.hsmibot.alert.entity.AlertRecipient;
import java.time.LocalDateTime;

public record NotificationResponse(Long id, Long alertId, String title, String deliveryChannel,
                                   String deliveryStatus, LocalDateTime sentAt, LocalDateTime deliveredAt,
                                   LocalDateTime readAt) {
    public static NotificationResponse from(AlertRecipient r) {
        return new NotificationResponse(r.getAlertRecipientId(), r.getAlert().getAlertId(),
                r.getAlert().getTitle(), r.getDeliveryChannel(), r.getDeliveryStatus(), r.getSentAt(),
                r.getDeliveredAt(), r.getReadAt());
    }
}
