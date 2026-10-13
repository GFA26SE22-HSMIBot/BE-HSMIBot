package com.hsmibot.alert.api;

import com.hsmibot.alert.entity.AlertRecipient;
import java.time.LocalDateTime;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Lịch sử gửi/đọc của một ALERT_RECIPIENT; không khẳng định delivery khi chưa có sent_at.")
public record NotificationResponse(Long id, Long alertId, String title, String deliveryChannel,
                                   String deliveryStatus, LocalDateTime sentAt, LocalDateTime deliveredAt,
                                   LocalDateTime readAt) {
    public static NotificationResponse from(AlertRecipient r) {
        return new NotificationResponse(r.getAlertRecipientId(), r.getAlert().getAlertId(),
                r.getAlert().getTitle(), r.getDeliveryChannel(), r.getDeliveryStatus(), r.getSentAt(),
                r.getDeliveredAt(), r.getReadAt());
    }
}
