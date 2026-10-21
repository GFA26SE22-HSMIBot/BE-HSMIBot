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
    private final com.hsmibot.house.service.HousePolicyService policies;
    private final com.hsmibot.security.SystemAccess access;
    private final com.hsmibot.house.service.HouseAccess houseAccess;
    public AlertService(AlertRepository alerts, AlertRecipientRepository recipients, com.hsmibot.house.service.HousePolicyService policies, com.hsmibot.security.SystemAccess access,com.hsmibot.house.service.HouseAccess houseAccess) { this.alerts = alerts; this.recipients = recipients; this.policies=policies;this.access=access;this.houseAccess=houseAccess; }

    @Transactional(readOnly = true)
    public Page<AlertResponse> list(Long accountId, Long houseId, String type, String severity, String status, LocalDateTime from, LocalDateTime to, Boolean unread, Pageable page) {
        access.user(accountId);
        if(houseId!=null)policies.require(accountId,houseId,com.hsmibot.house.service.HousePolicyService.Permission.HISTORY);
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
        access.user(accountId);
        var a = alerts.findById(alertId).orElseThrow(() -> new ResourceNotFoundException("Alert not found"));
        try {
            policies.require(accountId, houseId(a), com.hsmibot.house.service.HousePolicyService.Permission.HISTORY);
        } catch (com.hsmibot.common.api.ApiException denied) {
            // Do not disclose whether an alert exists to an account without House access.
            throw new ResourceNotFoundException("Alert not found");
        }
        return AlertResponse.from(a, recipients.findByAlertAlertIdAndHouseMemberAccountAccountId(alertId, accountId).orElse(null));
    }
    @Transactional
    public AlertResponse markRead(Long accountId, Long alertId, boolean read) {
        var a=alerts.findById(alertId).orElseThrow(()->new ResourceNotFoundException("Alert not found"));
        Long hid=houseId(a);
        var membership=houseAccess.member(accountId,hid);
        var r = recipients.findByAlertAlertIdAndHouseMemberAccountAccountId(alertId, accountId).orElseGet(()->{
            var recipient=new AlertRecipient();recipient.setAlert(a);recipient.setHouseMember(membership);recipient.setDeliveryChannel("IN_APP");recipient.setDeliveryOrder(recipients.countByAlertAlertId(alertId));recipient.setDeliveryStatus("DELIVERED");recipient.setDeliveredAt(LocalDateTime.now());return recipient;
        });
        policies.require(accountId,r.getHouseMember().getHouse().getHouseId(),com.hsmibot.house.service.HousePolicyService.Permission.HISTORY);
        r.setReadAt(read ? LocalDateTime.now() : null); recipients.save(r);
        return AlertResponse.from(r.getAlert(), r);
    }

    private Long houseId(com.hsmibot.alert.entity.Alert alert) {
        if (alert.getMissionEvent() != null && alert.getMissionEvent().getMission() != null
                && alert.getMissionEvent().getMission().getRobot() != null) {
            return alert.getMissionEvent().getMission().getRobot().getHouse().getHouseId();
        }
        if (alert.getZone() != null && alert.getZone().getMap() != null
                && alert.getZone().getMap().getHouse() != null) {
            return alert.getZone().getMap().getHouse().getHouseId();
        }
        throw new ResourceNotFoundException("Alert has no house reference");
    }
    @Transactional(readOnly = true)
    public long unreadCount(Long accountId) { return recipients.countUnreadForAccount(accountId); }
    @Transactional(readOnly = true)
    public Page<NotificationResponse> history(Long accountId, Long houseId, String status, LocalDateTime from, LocalDateTime to, Pageable page) {
        access.user(accountId);
        if(houseId!=null)policies.require(accountId,houseId,com.hsmibot.house.service.HousePolicyService.Permission.HISTORY);
        if (from != null && to != null && !from.isBefore(to)) throw new IllegalArgumentException("from must be before to");
        return recipients.findHistory(accountId, houseId, status, from, to, page).map(NotificationResponse::from);
    }
    public static class ResourceNotFoundException extends RuntimeException { public ResourceNotFoundException(String m) { super(m); } }
}
