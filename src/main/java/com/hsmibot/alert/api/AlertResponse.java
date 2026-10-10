package com.hsmibot.alert.api;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.entity.AlertRecipient;
import java.time.LocalDateTime;

public record AlertResponse(Long id, String type, String severity, String title, String message,
                            String source, String status, LocalDateTime createdAt, LocalDateTime readAt) {
    public static AlertResponse from(Alert a, AlertRecipient r) {
        return new AlertResponse(a.getAlertId(), a.getAlertType(), a.getSeverity(), a.getTitle(),
                a.getMessage(), a.getSource(), a.getStatus(), a.getCreatedAt(), r == null ? null : r.getReadAt());
    }
}
