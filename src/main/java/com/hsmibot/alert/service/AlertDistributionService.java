package com.hsmibot.alert.service;

import com.hsmibot.alert.api.AlertDispatchResponse;
import com.hsmibot.alert.entity.*;
import com.hsmibot.alert.repository.*;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.MemberStatus;
import com.hsmibot.house.repository.HouseMemberRepository;
import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.mission.repository.MissionEventRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;

@Service
public class AlertDistributionService {
    private final AlertRepository alerts;
    private final com.hsmibot.house.service.HouseAccess access;
    private final com.hsmibot.house.service.HousePolicyService policies;
    private final AlertRecipientRepository recipients;
    private final HouseMemberRepository members;
    private final MissionEventRepository events;

    public AlertDistributionService(AlertRepository alerts, AlertRecipientRepository recipients,
                                    HouseMemberRepository members, MissionEventRepository events, com.hsmibot.house.service.HouseAccess access, com.hsmibot.house.service.HousePolicyService policies) {
        this.alerts = alerts; this.recipients = recipients; this.members = members; this.events = events;this.access=access;this.policies=policies;
    }

    @Transactional
    public AlertDispatchResponse distribute(Long accountId, Long missionEventId) {
        MissionEvent event = events.findById(missionEventId).orElseThrow(() -> error(404, "MISSION_EVENT_NOT_FOUND", "Không tìm thấy Mission Event."));
        if (event.getMission() == null || event.getMission().getRobot() == null || event.getMission().getRobot().getHouse() == null)
            throw error(409, "ALERT_HOUSE_UNRESOLVED", "Mission Event chưa xác định được House của Robot.");
        var house = event.getMission().getRobot().getHouse();
        access.lock(house.getHouseId());access.owner(accountId,house.getHouseId());
        boolean accessible = members.findByHouseHouseIdAndStatusAndAccountIsNotNull(house.getHouseId(), MemberStatus.ACTIVE)
                .stream().anyMatch(m -> m.getAccount() != null && m.getAccount().getAccountId().equals(accountId));
        if (!accessible) throw error(403, "HOUSE_ACCESS_DENIED", "Bạn không có quyền trong House của Robot.");

        var existing = alerts.findByMissionEventMissionEventId(missionEventId);
        if (existing.isPresent())
            return new AlertDispatchResponse(existing.get().getAlertId(), house.getHouseId(), recipients.countByAlertAlertId(existing.get().getAlertId()));

        Alert alert = new Alert();
        alert.setMissionEvent(event); alert.setZone(event.getDetectedZone());
        alert.setAlertType(event.getEventType()); alert.setSeverity(event.getSeverity());
        alert.setTitle(event.getTitle()); alert.setMessage(event.getDescription()); alert.setSource(event.getSource());
        alert.setStatus("OPEN");
        alerts.save(alert);

        int order = 0;
        for (var member : members.findByHouseHouseIdAndStatusAndAccountIsNotNull(house.getHouseId(), MemberStatus.ACTIVE)) {
            if(member.getAccount().getStatus()!=com.hsmibot.account.entity.AccountStatus.ACTIVE||member.getAccount().getEmailVerifiedAt()==null)continue;
            if(member.getRole()==com.hsmibot.house.entity.MemberRole.MEMBER && !policies.get(member.getAccount().getAccountId(),house.getHouseId()).memberHistoryEnabled()) continue;
            var recipient = new AlertRecipient(); recipient.setAlert(alert); recipient.setHouseMember(member);
            recipient.setDeliveryChannel("IN_APP"); recipient.setDeliveryOrder(order++); recipient.setDeliveryStatus("PENDING");
            recipient.setLocationSnapshot(AlertLocationSnapshot.from(alert));
            recipients.save(recipient);
        }
        return new AlertDispatchResponse(alert.getAlertId(), house.getHouseId(), order);
    }

    private ApiException error(int status, String code, String message) { return new ApiException(HttpStatus.valueOf(status), code, message); }
}
