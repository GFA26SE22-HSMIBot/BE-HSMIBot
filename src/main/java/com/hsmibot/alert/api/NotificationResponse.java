package com.hsmibot.alert.api;

import com.hsmibot.alert.entity.AlertRecipient;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Lịch sử gửi/đọc của một ALERT_RECIPIENT; không khẳng định delivery khi chưa có sent_at.")
public record NotificationResponse(Long id, Long alertId, String type, String severity, String title,
                                   String message, String source, String alertStatus, LocalDateTime alertCreatedAt,
                                   AlertEventResponse event, String deliveryChannel, String deliveryStatus,
                                   LocalDateTime sentAt, LocalDateTime deliveredAt, LocalDateTime readAt,
                                   AlertLocationResponse location,
                                   Long robotId, String locationStatus, String locationSource, Instant locationTimestamp,
                                   List<AlertEvidenceItem> evidence) {

    public static NotificationResponse from(AlertRecipient r) {
        return from(r, List.of());
    }

    public static NotificationResponse from(AlertRecipient r, List<AlertEvidenceItem> evidence) {
        var alert = r.getAlert();
        return new NotificationResponse(r.getAlertRecipientId(), alert.getAlertId(), alert.getAlertType(),
                alert.getSeverity(), alert.getTitle(), alert.getMessage(), alert.getSource(), alert.getStatus(),
                alert.getCreatedAt(), AlertEventResponse.from(alert), r.getDeliveryChannel(), r.getDeliveryStatus(),
                r.getSentAt(), r.getDeliveredAt(), r.getReadAt(),
                r.getLocationSnapshot() == null ? AlertLocationResponse.from(alert) : AlertLocationResponse.from(r.getLocationSnapshot()),
                alert.getRobotId(), alert.getLocationStatus(), alert.getLocationSource(), alert.getPoseTimestamp(),
                evidence == null ? List.of() : evidence);
    }
}
