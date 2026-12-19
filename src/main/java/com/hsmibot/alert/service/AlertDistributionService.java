package com.hsmibot.alert.service;

import com.hsmibot.alert.api.AlertDispatchResponse;
import com.hsmibot.alert.engine.AlertLocationResolver;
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
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;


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
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    private final Duration cooldown;
    private final com.hsmibot.realtime.HouseRealtimePublisher realtime;
    private final AlertLocationResolver locations;

    @Autowired
    public AlertDistributionService(AlertRepository alerts, AlertRecipientRepository recipients,
                                    HouseMemberRepository members, MissionEventRepository events,
                                    com.hsmibot.house.service.HouseAccess access,
                                    com.hsmibot.house.service.HousePolicyService policies,
                                    com.hsmibot.realtime.HouseRealtimePublisher realtime,
                                    AlertEvidenceRepository evidenceRepo,
                                    MediaRepository mediaRepo,
                                    org.springframework.jdbc.core.JdbcTemplate jdbc,
                                    @Lazy AlertLocationResolver locations,
                                    @Value("${app.alert.cooldown:PT5M}") Duration cooldown) {
        this.alerts = alerts; this.recipients = recipients; this.members = members; this.events = events; this.access = access; this.policies = policies;
        this.realtime = realtime;
        this.evidenceRepo = evidenceRepo;
        this.mediaRepo = mediaRepo;
        this.jdbc = jdbc;
        this.locations = locations;
        this.cooldown = cooldown == null || cooldown.isNegative() ? Duration.ZERO : cooldown;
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
        alert.setMissionEvent(event);
        alert.setAlertType(event.getEventType()); alert.setSeverity(event.getSeverity());
        alert.setTitle(event.getTitle()); alert.setMessage(event.getDescription()); alert.setSource(event.getSource());
        alert.setStatus("OPEN"); alert.setCreatedAt(LocalDateTime.now()); alert.setHouse(house); alert.setDedupeKey("mission-event:" + missionEventId);
        alert.setCooldownKey(cooldownKey(event.getEventType(), event.getSeverity(), house.getHouseId())); alert.setCooldownUntil(LocalDateTime.now().plus(cooldown));
        var occurredAt = event.getOccurredAt() == null ? Instant.now() : event.getOccurredAt().toInstant(ZoneOffset.UTC);
        locations.initialize(alert, house.getHouseId(), event.getMission().getRobot().getRobotId(), occurredAt, event.getMission());
        alerts.save(alert);
        linkEvidence(alert, mediaIds, true);

        int order = 0;
        for (var member : members.findByHouseHouseIdAndStatusAndAccountIsNotNull(house.getHouseId(), MemberStatus.ACTIVE)) {
            if(member.getAccount().getStatus()!=com.hsmibot.account.entity.AccountStatus.ACTIVE||member.getAccount().getEmailVerifiedAt()==null)continue;
            if(member.getRole()==com.hsmibot.house.entity.MemberRole.MEMBER && !policies.hasPermission(member.getAccount().getAccountId(), house.getHouseId(), com.hsmibot.house.service.HousePolicyService.Permission.HISTORY)) continue;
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
        linkEvidence(alert, mediaIds, true);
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
                LocalDateTime.now(ZoneOffset.UTC), cooldownUntil, List.of());
    }

    @Transactional
    public AlertDispatchResponse distributeEnvironmentAlert(com.hsmibot.robot.entity.Robot robot, String type,
            String severity, String title, String message, String dedupeKey, String cooldownKey,
            LocalDateTime cooldownUntil, List<Long> mediaIds) {
        return distributeEnvironmentAlert(robot, type, severity, title, message, dedupeKey, cooldownKey,
                LocalDateTime.now(ZoneOffset.UTC), cooldownUntil, mediaIds);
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
        return distributeEnvironmentAlert(robot, type, severity, title, message, dedupeKey, cooldownKey,
                now, cooldownUntil, mediaIds, now.toInstant(ZoneOffset.UTC));
    }

    @Transactional
    public AlertDispatchResponse distributeEnvironmentAlert(com.hsmibot.robot.entity.Robot robot, String type,
            String severity, String title, String message, String dedupeKey, String cooldownKey,
            LocalDateTime now, LocalDateTime cooldownUntil, List<Long> mediaIds, Instant observedAt) {
        return distributeEnvironmentAlert(robot, type, severity, title, message, dedupeKey, cooldownKey,
                now, cooldownUntil, mediaIds,
                alert -> locations.initialize(alert, robot.getHouse().getHouseId(), robot.getRobotId(), observedAt, null));
    }

    @Transactional
    public AlertDispatchResponse distributeEnvironmentAlert(com.hsmibot.robot.entity.Robot robot, String type,
            String severity, String title, String message, String dedupeKey, String cooldownKey,
            LocalDateTime now, LocalDateTime cooldownUntil, List<Long> mediaIds,
            java.util.function.Consumer<Alert> initialize) {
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
                    linkEvidence(cooled.get(), mediaIds, false);
                    return result(cooled.get(), house.getHouseId(), false, true);
                }
            }
        }
        Alert alert = new Alert();
        alert.setAlertType(type); alert.setSeverity(severity); alert.setTitle(title); alert.setMessage(message);
        alert.setSource("ROBOT"); alert.setStatus("OPEN"); alert.setCreatedAt(now);
        alert.setHouse(house); alert.setDedupeKey(dedupeKey);
        alert.setCooldownKey(cooldownKey); alert.setCooldownUntil(cooldownUntil);
        initialize.accept(alert);
        long alertStarted = System.nanoTime();
        alerts.save(alert);
        var primaryEvidence = linkEvidence(alert, mediaIds, true);

        long recipientsStarted = System.nanoTime();
        int recipientCount = insertLiveRecipients(alert, house.getHouseId());
        if (dedupeKey != null && dedupeKey.startsWith("live-fire-event:")) {
            org.slf4j.LoggerFactory.getLogger(AlertDistributionService.class).info(
                    "FIRE_NOTIFICATION_SAVED dedupeKey={} alertId={} alertMs={} recipients={} recipientMs={}",
                    dedupeKey, alert.getAlertId(), (recipientsStarted - alertStarted) / 1_000_000,
                    recipientCount, (System.nanoTime() - recipientsStarted) / 1_000_000);
        }
        realtime.alertCreated(alert, house.getHouseId(), primaryEvidence);
        return new AlertDispatchResponse(alert.getAlertId(), house.getHouseId(), recipientCount, false, false,
                alert.getCooldownUntil());
    }

    private int insertLiveRecipients(Alert alert, Long houseId) {
        var snapshot = AlertLocationSnapshot.from(alert);
        return jdbc.update("""
                INSERT INTO alert_recipient (
                    alert_id, house_member_id, delivery_channel, delivery_order, delivery_status,
                    snapshot_house_id, snapshot_house_name, snapshot_map_id, snapshot_map_name,
                    snapshot_map_version, snapshot_map_resolution, snapshot_map_origin_x,
                    snapshot_map_origin_y, snapshot_map_origin_yaw, snapshot_frame_id,
                    snapshot_zone_id, snapshot_zone_key, snapshot_zone_name, snapshot_zone_boundary
                )
                SELECT ?, hm.house_member_id, 'IN_APP',
                       CAST(ROW_NUMBER() OVER (ORDER BY hm.house_member_id) - 1 AS integer), 'PENDING',
                       ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?
                FROM house_member hm
                JOIN house h ON h.house_id = hm.house_id
                JOIN account a ON a.account_id = hm.account_id
                WHERE h.house_id = ? AND h.status = 'ACTIVE' AND hm.status = 'ACTIVE'
                  AND a.system_role = 'USER' AND a.status = 'ACTIVE' AND a.email_verified_at IS NOT NULL
                  AND (hm.role = 'OWNER'
                       OR EXISTS (
                           SELECT 1 FROM house_member_permission mp
                           WHERE mp.house_member_id = hm.house_member_id AND mp.history_enabled = TRUE
                       )
                       OR (NOT EXISTS (
                               SELECT 1 FROM house_member_permission mp2
                               WHERE mp2.house_member_id = hm.house_member_id
                           )
                           AND EXISTS (
                               SELECT 1 FROM house_access_policy policy
                               WHERE policy.house_id = h.house_id AND policy.member_history_enabled = TRUE
                           )))
                """, alert.getAlertId(),
                snapshot == null ? null : snapshot.getHouseId(),
                snapshot == null ? null : snapshot.getHouseName(),
                snapshot == null ? null : snapshot.getMapId(),
                snapshot == null ? null : snapshot.getMapName(),
                snapshot == null ? null : snapshot.getMapVersion(),
                snapshot == null ? null : snapshot.getResolution(),
                snapshot == null ? null : snapshot.getOriginX(),
                snapshot == null ? null : snapshot.getOriginY(),
                snapshot == null ? null : snapshot.getOriginYaw(),
                snapshot == null ? null : snapshot.getFrameId(),
                snapshot == null ? null : snapshot.getZoneId(),
                snapshot == null ? null : snapshot.getZoneKey(),
                snapshot == null ? null : snapshot.getZoneName(),
                snapshot == null ? null : snapshot.getBoundaryData(), houseId);
    }

    private com.hsmibot.media.entity.Media linkEvidence(Alert alert, List<Long> mediaIds, boolean orderKnownEmpty) {
        if (evidenceRepo == null || mediaRepo == null || mediaIds == null || mediaIds.isEmpty()) return null;
        boolean newAlert = orderKnownEmpty;
        int order = newAlert ? 0 : (int) evidenceRepo.countByAlertAlertId(alert.getAlertId());
        com.hsmibot.media.entity.Media primary = null;
        for (Long mId : new java.util.LinkedHashSet<>(mediaIds)) {
            if (mId == null) continue;
            var mediaOpt = mediaRepo.findById(mId);
            if (mediaOpt.isPresent()) {
                var media = mediaOpt.get();
                if (!newAlert && evidenceRepo.existsByAlertAlertIdAndMediaMediaId(alert.getAlertId(), mId)) continue;
                if (order == 0) primary = media;
                var evidence = new AlertEvidence();
                evidence.setAlert(alert);
                evidence.setMedia(media);
                evidence.setEvidenceRole(order == 0 ? "PRIMARY" : "SUPPORTING");
                evidence.setSortOrder(order++);
                evidence.setCreatedAt(alert.getCreatedAt() != null ? alert.getCreatedAt() : LocalDateTime.now());
                evidenceRepo.save(evidence);
            }
        }
        return primary;
    }

    /** Attach additional media evidence to an existing alert (escalation / multi-source). */
    @Transactional
    public void linkEvidenceToAlert(Long alertId, List<Long> mediaIds) {
        if (alertId == null || mediaIds == null || mediaIds.isEmpty()) return;
        alerts.findById(alertId).ifPresent(alert -> linkEvidence(alert, mediaIds, false));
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
            if ("GAS".equals(a.getAlertType()) || "AIR_QUALITY".equals(a.getAlertType())
                    || "GAS_LEAK_SUSPECTED".equals(a.getAlertType()) || "AIR_QUALITY_WARNING".equals(a.getAlertType())
                    || "ENVIRONMENT_SENSOR_SATURATED".equals(a.getAlertType())) {
                realtime.alertUpdated(a, a.getHouse().getHouseId(), a.getSeverity(), a.getSeverity(), "RESOLVED");
            }
        });
    }

    public void reopenForRecipients(Long alertId) {
        recipients.reopenForRecipients(alertId);
    }

    private String cooldownKey(String type,String severity,Long houseId){return houseId+"|"+String.valueOf(type).toUpperCase()+"|"+String.valueOf(severity).toUpperCase();}
    private AlertDispatchResponse result(Alert a,Long houseId,boolean dedup,boolean suppressed){return result(a,houseId,dedup,suppressed,recipients.countByAlertAlertId(a.getAlertId()));}
    private AlertDispatchResponse result(Alert a,Long houseId,boolean dedup,boolean suppressed,int count){
        if(!dedup && !suppressed) realtime.alertCreated(a, houseId);
        return new AlertDispatchResponse(a.getAlertId(),houseId,count,dedup,suppressed,a.getCooldownUntil());
    }

    private ApiException error(int status, String code, String message) { return new ApiException(HttpStatus.valueOf(status), code, message); }
}
