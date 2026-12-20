package com.hsmibot.alert.api;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.entity.AlertRecipient;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Thông tin cảnh báo và trạng thái đọc của account hiện tại.")
public record AlertResponse(Long id, String type, String severity, String title, String message,
                            String source, String status, LocalDateTime createdAt, LocalDateTime readAt,
                            AlertLocationResponse location, AlertEventResponse event,
                            List<AlertEvidenceItem> evidence,
                            String category,
                            String zoneNameSnapshot,
                            String locationStatus,
                            String locationSource,
                            BigDecimal positionX,
                            BigDecimal positionY,
                            BigDecimal robotYaw,
                            Long robotId,
                            Instant locationTimestamp,
                            Instant firstDetectedAt,
                            Instant lastDetectedAt,
                            List<AlertSeverityHistoryItem> severityHistory,
                            Instant eventAt, Instant locationResolvedAt, String mapHash) {

    public static AlertResponse from(Alert a, AlertRecipient r) {
        return from(a, r, List.of(), List.of());
    }

    public static AlertResponse from(Alert a, AlertRecipient r, List<AlertEvidenceItem> evidence) {
        return from(a, r, evidence, List.of());
    }

    public static AlertResponse from(Alert a, AlertRecipient r, List<AlertEvidenceItem> evidence,
                                     List<AlertSeverityHistoryItem> severityHistory) {
        AlertLocationResponse location = r != null && r.getLocationSnapshot() != null
                ? AlertLocationResponse.from(r.getLocationSnapshot())
                : AlertLocationResponse.from(a);
        return new AlertResponse(a.getAlertId(), a.getAlertType(), a.getSeverity(), a.getTitle(),
                a.getMessage(), a.getSource(), a.getStatus(), a.getCreatedAt(), r == null ? null : r.getReadAt(),
                location, AlertEventResponse.from(a), evidence == null ? List.of() : evidence,
                a.getCategory(), a.getZoneNameSnapshot(), a.getLocationStatus(), a.getLocationSource(),
                a.getPositionX(), a.getPositionY(), a.getRobotYaw(),
                a.getRobotId(), a.getPoseTimestamp(),
                a.getFirstDetectedAt(), a.getLastDetectedAt(),
                severityHistory == null ? List.of() : severityHistory,
                a.getObservationTimestamp(), a.getLocationResolvedAt(), a.getLocationMapHash());
    }
}
