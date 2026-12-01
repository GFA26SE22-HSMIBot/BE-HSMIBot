package com.hsmibot.alert.service;

import com.hsmibot.alert.api.*;
import com.hsmibot.alert.entity.AlertRecipient;
import com.hsmibot.alert.repository.*;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class AlertService {
    private final AlertRepository alerts;
    private final AlertRecipientRepository recipients;
    private final AlertEvidenceRepository evidenceRepo;
    private final AlertSeverityHistoryRepository severityHistory;
    private final com.hsmibot.house.service.HousePolicyService policies;
    private final com.hsmibot.security.SystemAccess access;
    private final com.hsmibot.house.service.HouseAccess houseAccess;
    private final com.hsmibot.realtime.HouseRealtimePublisher realtime;

    @org.springframework.beans.factory.annotation.Autowired
    public AlertService(AlertRepository alerts, AlertRecipientRepository recipients,
                        AlertEvidenceRepository evidenceRepo,
                        @org.springframework.beans.factory.annotation.Autowired(required = false)
                        AlertSeverityHistoryRepository severityHistory,
                        com.hsmibot.house.service.HousePolicyService policies,
                        com.hsmibot.security.SystemAccess access,
                        com.hsmibot.house.service.HouseAccess houseAccess,
                        @org.springframework.beans.factory.annotation.Autowired(required = false) com.hsmibot.realtime.HouseRealtimePublisher realtime) {
        this.alerts = alerts;
        this.recipients = recipients;
        this.evidenceRepo = evidenceRepo;
        this.severityHistory = severityHistory;
        this.policies = policies;
        this.access = access;
        this.houseAccess = houseAccess;
        this.realtime = realtime;
    }

    public AlertService(AlertRepository alerts, AlertRecipientRepository recipients,
                        AlertEvidenceRepository evidenceRepo,
                        com.hsmibot.house.service.HousePolicyService policies,
                        com.hsmibot.security.SystemAccess access,
                        com.hsmibot.house.service.HouseAccess houseAccess) {
        this(alerts, recipients, evidenceRepo, null, policies, access, houseAccess, null);
    }

    public AlertService(AlertRepository alerts, AlertRecipientRepository recipients,
                        com.hsmibot.house.service.HousePolicyService policies,
                        com.hsmibot.security.SystemAccess access,
                        com.hsmibot.house.service.HouseAccess houseAccess) {
        this(alerts, recipients, null, null, policies, access, houseAccess, null);
    }

    @Transactional(readOnly = true)
    public Page<AlertResponse> list(Long accountId, Long houseId, String type, String severity, String status, LocalDateTime from, LocalDateTime to, Boolean unread, Pageable page) {
        access.user(accountId);
        if (houseId != null) policies.require(accountId, houseId, com.hsmibot.house.service.HousePolicyService.Permission.HISTORY);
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
                .stream().collect(Collectors.toMap(r -> r.getAlert().getAlertId(), r -> r, (r1, r2) -> r1));
        Map<Long, List<AlertEvidenceItem>> evidenceMap = loadEvidenceMap(alertIds);
        Map<Long, List<AlertSeverityHistoryItem>> historyMap = loadSeverityHistoryMap(alertIds);
        return alertPage.map(a -> AlertResponse.from(a, recipientMap.get(a.getAlertId()),
                evidenceMap.getOrDefault(a.getAlertId(), List.of()),
                historyMap.getOrDefault(a.getAlertId(), List.of())));
    }

    @Transactional(readOnly = true)
    public AlertResponse get(Long accountId, Long alertId) {
        access.user(accountId);
        var a = alerts.findById(alertId).orElseThrow(() -> new ResourceNotFoundException("Alert not found"));
        try {
            policies.require(accountId, houseId(a), com.hsmibot.house.service.HousePolicyService.Permission.HISTORY);
        } catch (com.hsmibot.common.api.ApiException denied) {
            throw new ResourceNotFoundException("Alert not found");
        }
        List<AlertEvidenceItem> evidence = loadEvidence(alertId);
        return AlertResponse.from(a, recipients.findByAlertAlertIdAndHouseMemberAccountAccountId(alertId, accountId).orElse(null),
                evidence, loadSeverityHistory(alertId));
    }

    @Transactional
    public AlertResponse markRead(Long accountId, Long alertId, boolean read) {
        var a = alerts.findById(alertId).orElseThrow(() -> new ResourceNotFoundException("Alert not found"));
        Long hid = houseId(a);
        var membership = houseAccess.member(accountId, hid);
        var r = recipients.findByAlertAlertIdAndHouseMemberAccountAccountId(alertId, accountId).orElseGet(() -> {
            var recipient = new AlertRecipient();
            recipient.setAlert(a);
            recipient.setHouseMember(membership);
            recipient.setDeliveryChannel("IN_APP");
            recipient.setDeliveryOrder(recipients.countByAlertAlertId(alertId));
            recipient.setDeliveryStatus("DELIVERED");
            recipient.setDeliveredAt(LocalDateTime.now());
            return recipient;
        });
        policies.require(accountId, r.getHouseMember().getHouse().getHouseId(), com.hsmibot.house.service.HousePolicyService.Permission.HISTORY);
        r.setReadAt(read ? LocalDateTime.now() : null);
        recipients.save(r);
        if (realtime != null) {
            realtime.alertRead(hid, alertId, accountId, read, r.getReadAt());
        }
        List<AlertEvidenceItem> evidence = loadEvidence(alertId);
        return AlertResponse.from(r.getAlert(), r, evidence, loadSeverityHistory(alertId));
    }

    @Transactional
    public int markAllRead(Long accountId, Long houseId) {
        access.user(accountId);
        if (houseId != null) {
            policies.require(accountId, houseId, com.hsmibot.house.service.HousePolicyService.Permission.HISTORY);
        }
        var unreadPage = alerts.findUnreadForAccount(accountId, houseId, null, null, null, null, null, Pageable.unpaged());
        var unreadList = unreadPage.getContent();
        if (unreadList.isEmpty()) {
            return 0;
        }
        var alertIds = unreadList.stream().map(com.hsmibot.alert.entity.Alert::getAlertId).toList();
        var existing = recipients.findByAlertAlertIdInAndHouseMemberAccountAccountId(alertIds, accountId)
                .stream().collect(Collectors.toMap(r -> r.getAlert().getAlertId(), r -> r, (r1, r2) -> r1));
        LocalDateTime now = LocalDateTime.now();
        int updated = 0;
        java.util.Set<Long> affectedHouses = new java.util.HashSet<>();
        for (var a : unreadList) {
            Long hId = houseId(a);
            if (hId != null) affectedHouses.add(hId);
            var r = existing.get(a.getAlertId());
            if (r == null) {
                var membership = houseAccess.member(accountId, hId);
                r = new AlertRecipient();
                r.setAlert(a);
                r.setHouseMember(membership);
                r.setDeliveryChannel("IN_APP");
                r.setDeliveryOrder(recipients.countByAlertAlertId(a.getAlertId()));
                r.setDeliveryStatus("DELIVERED");
                r.setDeliveredAt(now);
            }
            if (r.getReadAt() == null) {
                r.setReadAt(now);
                recipients.save(r);
                updated++;
            }
        }
        if (realtime != null && updated > 0) {
            if (houseId != null) {
                realtime.alertReadAll(houseId, accountId, now, updated);
            } else {
                for (Long hId : affectedHouses) {
                    realtime.alertReadAll(hId, accountId, now, updated);
                }
            }
        }
        return updated;
    }

    @Transactional
    public void unlinkEvidence(Long accountId, Long alertId, Long mediaId) {
        access.user(accountId);
        var a = alerts.findById(alertId).orElseThrow(() -> new ResourceNotFoundException("Alert not found"));
        houseAccess.owner(accountId, houseId(a));
        if (evidenceRepo == null) return;
        var link = evidenceRepo.findByAlertAlertIdAndMediaMediaId(alertId, mediaId)
                .orElseThrow(() -> new ResourceNotFoundException("Alert evidence link not found"));
        evidenceRepo.delete(link);
    }

    private List<AlertEvidenceItem> loadEvidence(Long alertId) {
        if (evidenceRepo == null || alertId == null) return List.of();
        return evidenceRepo.findByAlertAlertIdOrderBySortOrderAsc(alertId)
                .stream().map(AlertEvidenceItem::from).toList();
    }

    private Map<Long, List<AlertEvidenceItem>> loadEvidenceMap(List<Long> alertIds) {
        if (evidenceRepo == null || alertIds == null || alertIds.isEmpty()) return Map.of();
        return evidenceRepo.findByAlertAlertIdInOrderBySortOrderAsc(alertIds)
                .stream().collect(Collectors.groupingBy(
                        ae -> ae.getAlert().getAlertId(),
                        Collectors.mapping(AlertEvidenceItem::from, Collectors.toList())
                ));
    }

    private List<AlertSeverityHistoryItem> loadSeverityHistory(Long alertId) {
        if (severityHistory == null || alertId == null) return List.of();
        return severityHistory.findByAlertAlertIdOrderByChangedAtAsc(alertId).stream()
                .map(AlertSeverityHistoryItem::from).toList();
    }

    private Map<Long, List<AlertSeverityHistoryItem>> loadSeverityHistoryMap(List<Long> alertIds) {
        if (severityHistory == null || alertIds == null || alertIds.isEmpty()) return Map.of();
        return severityHistory.findAllForAlerts(alertIds).stream()
                .collect(Collectors.groupingBy(
                        row -> row.getAlert().getAlertId(),
                        java.util.LinkedHashMap::new,
                        Collectors.mapping(AlertSeverityHistoryItem::from, Collectors.toList())
                ));
    }

    private Long houseId(com.hsmibot.alert.entity.Alert alert) {
        if (alert.getHouse() != null) {
            return alert.getHouse().getHouseId();
        }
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
        if (houseId != null) policies.require(accountId, houseId, com.hsmibot.house.service.HousePolicyService.Permission.HISTORY);
        if (from != null && to != null && !from.isBefore(to)) throw new IllegalArgumentException("from must be before to");
        var historyPage = recipients.findHistory(accountId, houseId, status, from, to, page);
        var alertIds = historyPage.getContent().stream().map(r -> r.getAlert().getAlertId()).distinct().toList();
        Map<Long, List<AlertEvidenceItem>> evidenceMap = loadEvidenceMap(alertIds);
        return historyPage.map(r -> NotificationResponse.from(r, evidenceMap.getOrDefault(r.getAlert().getAlertId(), List.of())));
    }

    public static class ResourceNotFoundException extends RuntimeException { public ResourceNotFoundException(String m) { super(m); } }
}
