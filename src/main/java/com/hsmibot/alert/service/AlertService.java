package com.hsmibot.alert.service;

import com.hsmibot.alert.api.*;
import com.hsmibot.alert.entity.AlertRecipient;
import com.hsmibot.alert.repository.*;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;

@Service
public class AlertService {
    private final AlertRepository alerts;
    private final AlertRecipientRepository recipients;
    public AlertService(AlertRepository alerts, AlertRecipientRepository recipients) { this.alerts = alerts; this.recipients = recipients; }

    @Transactional(readOnly = true)
    public Page<AlertResponse> list(Long accountId, Long houseId, String type, String severity, String status, LocalDateTime from, LocalDateTime to, Boolean unread, Pageable page) {
        if (from != null && to != null && !from.isBefore(to)) throw new IllegalArgumentException("from must be before to");
        if (type != null && type.isBlank() || severity != null && severity.isBlank() || status != null && status.isBlank()) throw new IllegalArgumentException("Filter values must not be blank");
        Page<com.hsmibot.alert.entity.Alert> alertPage;
        if (unread == null) {
            alertPage = alerts.findForAccount(accountId, houseId, type, severity, status, from, to, page);
        } else if (unread) {
            alertPage = alerts.findUnreadForAccount(accountId, houseId, type, severity, status, from, to, page);
        } else {
            alertPage = alerts.findReadForAccount(accountId, houseId, type, severity, status, from, to, page);
        }
        var alertList = alertPage.getContent();
        if (alertList.isEmpty()) {
            return alertPage.map(a -> null);
        }
        var alertIds = alertList.stream().map(com.hsmibot.alert.entity.Alert::getAlertId).toList();
        var recipientMap = recipients.findByAlertAlertIdInAndHouseMemberAccountAccountId(alertIds, accountId)
                .stream().collect(java.util.stream.Collectors.toMap(r -> r.getAlert().getAlertId(), r -> r, (r1, r2) -> r1));
        return alertPage.map(a -> AlertResponse.from(a, recipientMap.get(a.getAlertId())));
    }
    @Transactional(readOnly = true)
    public AlertResponse get(Long accountId, Long alertId) {
        var a = alerts.findAccessible(alertId, accountId).orElseThrow(() -> new ResourceNotFoundException("Alert not found"));
        return AlertResponse.from(a, recipients.findByAlertAlertIdAndHouseMemberAccountAccountId(alertId, accountId).orElse(null));
    }
    @Transactional
    public AlertResponse markRead(Long accountId, Long alertId, boolean read) {
        var r = recipients.findByAlertAlertIdAndHouseMemberAccountAccountId(alertId, accountId)
                .orElseThrow(() -> new ResourceNotFoundException("Alert not found"));
        r.setReadAt(read ? LocalDateTime.now() : null); recipients.save(r);
        return AlertResponse.from(r.getAlert(), r);
    }
    @Transactional(readOnly = true)
    public Page<NotificationResponse> history(Long accountId, Long houseId, String status, LocalDateTime from, LocalDateTime to, Pageable page) {
        if (from != null && to != null && !from.isBefore(to)) throw new IllegalArgumentException("from must be before to");
        return recipients.findHistory(accountId, houseId, status, from, to, page).map(NotificationResponse::from);
    }
    public static class ResourceNotFoundException extends RuntimeException { public ResourceNotFoundException(String m) { super(m); } }
}
