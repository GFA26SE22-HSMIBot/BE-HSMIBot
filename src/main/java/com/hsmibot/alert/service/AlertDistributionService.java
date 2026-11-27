package com.hsmibot.alert.service;

import com.hsmibot.alert.api.AlertDispatchResponse;
import com.hsmibot.alert.entity.*;
import com.hsmibot.alert.repository.*;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.MemberStatus;
import com.hsmibot.house.repository.HouseMemberRepository;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.mission.repository.MissionEventRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;


@Service
public class AlertDistributionService {
    private final AlertRepository alerts;
    private final com.hsmibot.house.service.HouseAccess access;
    private final com.hsmibot.house.service.HousePolicyService policies;
    private final AlertRecipientRepository recipients;
    private final HouseMemberRepository members;
    private final MissionEventRepository events;
    private final AlertEvidenceRepository evidenceRepo;
    private final MediaRepository mediaRepo;

    private final Duration cooldown;
    private final com.hsmibot.realtime.HouseRealtimePublisher realtime;

    @Autowired
    public AlertDistributionService(AlertRepository alerts, AlertRecipientRepository recipients,
                                    HouseMemberRepository members, MissionEventRepository events,
                                    com.hsmibot.house.service.HouseAccess access,
                                    com.hsmibot.house.service.HousePolicyService policies,
                                    com.hsmibot.realtime.HouseRealtimePublisher realtime,
                                    AlertEvidenceRepository evidenceRepo,
                                    MediaRepository mediaRepo,
                                    @Value("${app.alert.cooldown:PT5M}") Duration cooldown) {
        this.alerts = alerts; this.recipients = recipients; this.members = members; this.events = events; this.access = access; this.policies = policies;
        this.realtime = realtime;
        this.evidenceRepo = evidenceRepo;
        this.mediaRepo = mediaRepo;
        this.cooldown = cooldown == null || cooldown.isNegative() ? Duration.ZERO : cooldown;
    }

    public AlertDistributionService(AlertRepository alerts, AlertRecipientRepository recipients,
                                    HouseMemberRepository members, MissionEventRepository events,
                                    com.hsmibot.house.service.HouseAccess access,
                                    com.hsmibot.house.service.HousePolicyService policies,
                                    com.hsmibot.realtime.HouseRealtimePublisher realtime,
                                    Duration cooldown) {
        this(alerts, recipients, members, events, access, policies, realtime, null, null, cooldown);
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
        return distributeMissionEvent(event);
    }

    /** Mission NOTIFY/PUSH_ALERT path: the Mission start already authorized its requester and holds the House lock. */
    @Transactional
    public AlertDispatchResponse distributeMissionEvent(MissionEvent event) {
        return distributeMissionEvent(event, List.of());
    }

    @Transactional
    public AlertDispatchResponse distributeMissionEvent(MissionEvent event, List<Long> mediaIds) {
        if (event.getMission() == null || event.getMission().getRobot() == null || event.getMission().getRobot().getHouse() == null)
            throw error(409, "ALERT_HOUSE_UNRESOLVED", "Mission Event chưa xác định được House của Robot.");
        var house = event.getMission().getRobot().getHouse();
        Long missionEventId = event.getMissionEventId();
        var existing = alerts.findByMissionEventMissionEventId(missionEventId);
        if (existing.isPresent())
            return result(existing.get(), house.getHouseId(), true, false);

        Alert alert = new Alert();
        alert.setMissionEvent(event); alert.setZone(event.getDetectedZone());
        alert.setAlertType(event.getEventType()); alert.setSeverity(event.getSeverity());
        alert.setTitle(event.getTitle()); alert.setMessage(event.getDescription()); alert.setSource(event.getSource());
        alert.setStatus("OPEN"); alert.setCreatedAt(LocalDateTime.now()); alert.setHouse(house); alert.setDedupeKey("mission-event:" + missionEventId);
        alert.setCooldownKey(cooldownKey(event.getEventType(), event.getSeverity(), house.getHouseId())); alert.setCooldownUntil(LocalDateTime.now().plus(cooldown));
        alerts.save(alert);
        linkEvidence(alert, mediaIds);

        int order = 0;
        for (var member : members.findByHouseHouseIdAndStatusAndAccountIsNotNull(house.getHouseId(), MemberStatus.ACTIVE)) {
            if(member.getAccount().getStatus()!=com.hsmibot.account.entity.AccountStatus.ACTIVE||member.getAccount().getEmailVerifiedAt()==null)continue;
            if(member.getRole()==com.hsmibot.house.entity.MemberRole.MEMBER && !policies.get(member.getAccount().getAccountId(),house.getHouseId()).memberHistoryEnabled()) continue;
            var recipient = new AlertRecipient(); recipient.setAlert(alert); recipient.setHouseMember(member);
            recipient.setDeliveryChannel("IN_APP"); recipient.setDeliveryOrder(order++); recipient.setDeliveryStatus("PENDING");
            recipient.setLocationSnapshot(AlertLocationSnapshot.from(alert));
            recipients.save(recipient);
        }
        return result(alert, house.getHouseId(), false, false, order);
    }

    @Transactional
    public AlertDispatchResponse distributeRobotAlert(Long accountId, com.hsmibot.robot.entity.Robot robot,
                                                      String type, String severity, String title, String message,
                                                      String source, String idempotencyKey) {
        return distributeRobotAlert(accountId, robot, type, severity, title, message, source, idempotencyKey, List.of());
    }

    @Transactional
    public AlertDispatchResponse distributeRobotAlert(Long accountId, com.hsmibot.robot.entity.Robot robot,
                                                      String type, String severity, String title, String message,
                                                      String source, String idempotencyKey, List<Long> mediaIds) {
        var house = robot.getHouse();
        if (house == null || !members.findByHouseHouseIdAndStatusAndAccountIsNotNull(house.getHouseId(), MemberStatus.ACTIVE)
                .stream().anyMatch(m -> m.getAccount() != null && m.getAccount().getAccountId().equals(accountId)))
            throw error(403, "HOUSE_ACCESS_DENIED", "Bạn không có quyền trong House của Robot.");
        var existing = alerts.findByDedupeKey(idempotencyKey); if (existing.isPresent()) return result(existing.get(), house.getHouseId(), true, false);
        String key=cooldownKey(type,severity,house.getHouseId());
        if (!cooldown.isZero()) { var cooled=alerts.findTopByHouseHouseIdAndCooldownKeyAndCreatedAtAfterOrderByCreatedAtDesc(house.getHouseId(),key,LocalDateTime.now().minus(cooldown)); if (cooled.isPresent()) return result(cooled.get(),house.getHouseId(),false,true); }
        Alert alert = new Alert(); alert.setAlertType(type); alert.setSeverity(severity); alert.setTitle(title);
        alert.setMessage(message); alert.setSource(source); alert.setStatus("OPEN"); alert.setCreatedAt(LocalDateTime.now());
        alert.setHouse(house); alert.setDedupeKey(idempotencyKey); alert.setCooldownKey(key); alert.setCooldownUntil(LocalDateTime.now().plus(cooldown)); alerts.save(alert);
        linkEvidence(alert, mediaIds);
        int order=0;
        for (var member : members.findByHouseHouseIdAndStatusAndAccountIsNotNull(house.getHouseId(), MemberStatus.ACTIVE)) {
            var recipient=new AlertRecipient(); recipient.setAlert(alert); recipient.setHouseMember(member); recipient.setDeliveryChannel("IN_APP");
            recipient.setDeliveryOrder(order++); recipient.setDeliveryStatus("PENDING"); recipient.setLocationSnapshot(AlertLocationSnapshot.from(alert)); recipients.save(recipient);
        }
        return result(alert, house.getHouseId(), false, false, order);
    }

    /**
     * System-originated environment / live-recognition alert: no caller account.
     * Dedupes on {@code dedupeKey}, then suppresses repeats for the same {@code cooldownKey}
     * while a previous alert's {@code cooldownUntil} is still in the future (or within the
     * window implied by the caller's {@code cooldownUntil}). Live UNKNOWN_PERSON uses
     * subjectToken in the key so one stranger cannot spam while another still alerts.
     * Recipients follow the Mission MEMBER history policy.
     */
    @Transactional
    public AlertDispatchResponse distributeEnvironmentAlert(com.hsmibot.robot.entity.Robot robot, String type,
            String severity, String title, String message, String dedupeKey, String cooldownKey,
            LocalDateTime cooldownUntil) {
        return distributeEnvironmentAlert(robot, type, severity, title, message, dedupeKey, cooldownKey,
                LocalDateTime.now(), cooldownUntil, List.of());
    }

    @Transactional
    public AlertDispatchResponse distributeEnvironmentAlert(com.hsmibot.robot.entity.Robot robot, String type,
            String severity, String title, String message, String dedupeKey, String cooldownKey,
            LocalDateTime cooldownUntil, List<Long> mediaIds) {
        return distributeEnvironmentAlert(robot, type, severity, title, message, dedupeKey, cooldownKey,
                LocalDateTime.now(), cooldownUntil, mediaIds);
    }

    @Transactional
    public AlertDispatchResponse distributeEnvironmentAlert(com.hsmibot.robot.entity.Robot robot, String type,
            String severity, String title, String message, String dedupeKey, String cooldownKey,
            LocalDateTime now, LocalDateTime cooldownUntil) {
        return distributeEnvironmentAlert(robot, type, severity, title, message, dedupeKey, cooldownKey,
                now, cooldownUntil, List.of());
    }

    /** Uses the evaluation instant consistently for persistence and cooldown calculations. */
    @Transactional
    public AlertDispatchResponse distributeEnvironmentAlert(com.hsmibot.robot.entity.Robot robot, String type,
            String severity, String title, String message, String dedupeKey, String cooldownKey,
            LocalDateTime now, LocalDateTime cooldownUntil, List<Long> mediaIds) {
        var house = robot == null ? null : robot.getHouse();
        if (house == null) throw error(409, "ALERT_HOUSE_UNRESOLVED", "Robot chưa thuộc House nào.");
        var existing = alerts.findByDedupeKey(dedupeKey);
        if (existing.isPresent()) return result(existing.get(), house.getHouseId(), true, false);
        if (cooldownKey != null && !cooldownKey.isBlank()) {
            Duration window = Duration.ofSeconds(60);
            if (cooldownUntil != null && cooldownUntil.isAfter(now)) {
                window = Duration.between(now, cooldownUntil);
            }
            if (!window.isZero() && !window.isNegative()) {
                var cooled = alerts.findTopByHouseHouseIdAndCooldownKeyAndCreatedAtAfterOrderByCreatedAtDesc(
                        house.getHouseId(), cooldownKey, now.minus(window));
                if (cooled.isPresent()) {
                    // Cooldown reuses the OPEN alert — still attach new evidence (never drop JPEG/MP4).
                    linkEvidence(cooled.get(), mediaIds);
                    return result(cooled.get(), house.getHouseId(), false, true);
                }
            }
        }
        Alert alert = new Alert();
        alert.setAlertType(type); alert.setSeverity(severity); alert.setTitle(title); alert.setMessage(message);
        alert.setSource("ROBOT"); alert.setStatus("OPEN"); alert.setCreatedAt(now);
        alert.setHouse(house); alert.setDedupeKey(dedupeKey);
        alert.setCooldownKey(cooldownKey); alert.setCooldownUntil(cooldownUntil);
        alerts.save(alert);
        linkEvidence(alert, mediaIds);

        int order = 0;
        for (var member : members.findByHouseHouseIdAndStatusAndAccountIsNotNull(house.getHouseId(), MemberStatus.ACTIVE)) {
            if (member.getAccount().getStatus() != com.hsmibot.account.entity.AccountStatus.ACTIVE
                    || member.getAccount().getEmailVerifiedAt() == null) continue;
            if (member.getRole() == com.hsmibot.house.entity.MemberRole.MEMBER
                    && !policies.get(member.getAccount().getAccountId(), house.getHouseId()).memberHistoryEnabled()) continue;
            var recipient = new AlertRecipient(); recipient.setAlert(alert); recipient.setHouseMember(member);
            recipient.setDeliveryChannel("IN_APP"); recipient.setDeliveryOrder(order++); recipient.setDeliveryStatus("PENDING");
            recipient.setLocationSnapshot(AlertLocationSnapshot.from(alert));
            recipients.save(recipient);
        }
        return result(alert, house.getHouseId(), false, false, order);
    }

    private void linkEvidence(Alert alert, List<Long> mediaIds) {
        if (evidenceRepo == null || mediaRepo == null || mediaIds == null || mediaIds.isEmpty()) return;
        int order = (int) evidenceRepo.countByAlertAlertId(alert.getAlertId());
        for (Long mId : mediaIds) {
            if (mId == null) continue;
            var mediaOpt = mediaRepo.findById(mId);
            if (mediaOpt.isPresent()) {
                var media = mediaOpt.get();
                if (evidenceRepo.existsByAlertAlertIdAndMediaMediaId(alert.getAlertId(), mId)) continue;
                var evidence = new AlertEvidence();
                evidence.setAlert(alert);
                evidence.setMedia(media);
                evidence.setEvidenceRole(order == 0 ? "PRIMARY" : "SUPPORTING");
                evidence.setSortOrder(order++);
                evidence.setCreatedAt(alert.getCreatedAt() != null ? alert.getCreatedAt() : LocalDateTime.now());
                evidenceRepo.save(evidence);
            }
        }
    }

    /** Attach additional media evidence to an existing alert (escalation / multi-source). */
    @Transactional
    public void linkEvidenceToAlert(Long alertId, List<Long> mediaIds) {
        if (alertId == null || mediaIds == null || mediaIds.isEmpty()) return;
        alerts.findById(alertId).ifPresent(alert -> linkEvidence(alert, mediaIds));
    }

    /**
     * Closes the alert an environment episode opened once the readings recovered.
     * FIRE_SAFETY / INTRUSION alerts from the Alert Engine are never auto-resolved here —
     * sensor recovery must not clear a fused fire incident.
     */
    @Transactional
    public void resolveEnvironmentAlert(Long alertId, LocalDateTime resolvedAt) {
        if (alertId == null) return;
        alerts.findById(alertId).filter(a -> !"RESOLVED".equals(a.getStatus())).ifPresent(a -> {
            String category = a.getCategory();
            if ("FIRE_SAFETY".equals(category) || "INTRUSION".equals(category)) return;
            if (a.isHasAiFire() || a.isHasSmoke() || a.isHasTemperature()) return;
            a.setStatus("RESOLVED"); a.setResolvedAt(resolvedAt);
        });
    }

    private String cooldownKey(String type,String severity,Long houseId){return houseId+"|"+String.valueOf(type).toUpperCase()+"|"+String.valueOf(severity).toUpperCase();}
    private AlertDispatchResponse result(Alert a,Long houseId,boolean dedup,boolean suppressed){return result(a,houseId,dedup,suppressed,recipients.countByAlertAlertId(a.getAlertId()));}
    private AlertDispatchResponse result(Alert a,Long houseId,boolean dedup,boolean suppressed,int count){
        if(!dedup && !suppressed) realtime.alertCreated(a, houseId);
        return new AlertDispatchResponse(a.getAlertId(),houseId,count,dedup,suppressed,a.getCooldownUntil());
    }

    private ApiException error(int status, String code, String message) { return new ApiException(HttpStatus.valueOf(status), code, message); }
}
