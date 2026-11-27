package com.hsmibot.alert.engine;

import com.hsmibot.alert.api.AlertDispatchResponse;
import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.entity.AlertObservationEntity;
import com.hsmibot.alert.entity.AlertSeverityHistory;
import com.hsmibot.alert.repository.AlertObservationRepository;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.alert.repository.AlertSeverityHistoryRepository;
import com.hsmibot.alert.service.AlertDistributionService;
import com.hsmibot.realtime.HouseRealtimePublisher;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Multi-source alert correlator. Backend is the sole severity authority for FIRE_SAFETY /
 * INTRUSION / ENVIRONMENTAL observations routed here.
 */
@Service
public class AlertEngineService {
    private static final Logger log = LoggerFactory.getLogger(AlertEngineService.class);

    private final AlertEngineSettings settings;
    private final AlertRepository alerts;
    private final AlertObservationRepository observations;
    private final AlertSeverityHistoryRepository history;
    private final AlertDistributionService distribution;
    private final PoseHistoryService poses;
    private final ZoneResolverService zones;
    private final RobotRepository robots;
    private final HouseRealtimePublisher realtime;

    public AlertEngineService(AlertEngineSettings settings, AlertRepository alerts,
                              AlertObservationRepository observations, AlertSeverityHistoryRepository history,
                              AlertDistributionService distribution, PoseHistoryService poses,
                              ZoneResolverService zones, RobotRepository robots,
                              HouseRealtimePublisher realtime) {
        this.settings = settings;
        this.alerts = alerts;
        this.observations = observations;
        this.history = history;
        this.distribution = distribution;
        this.poses = poses;
        this.zones = zones;
        this.robots = robots;
        this.realtime = realtime;
    }

    public boolean enabled() {
        return settings.isEnabled();
    }

    @Transactional
    public AlertEngineResult accept(AlertObservation obs) {
        if (obs == null) throw new IllegalArgumentException("observation required");
        Robot robot = robots.findById(obs.robotId()).filter(r -> r.getHouse() != null).orElse(null);
        if (robot == null) {
            log.warn("AlertEngine skipped: robot {} missing house", obs.robotId());
            return new AlertEngineResult(null, "NORMAL", false, false, false, true, "UNKNOWN", null);
        }
        Long houseId = robot.getHouse().getHouseId();

        var existingObs = observations.findByObservationKey(obs.observationKey());
        if (existingObs.isPresent()) {
            Alert a = existingObs.get().getAlert();
            return new AlertEngineResult(a.getAlertId(), a.getSeverity(), false, false, true, true,
                    a.getLocationStatus(), a.getZoneNameSnapshot());
        }

        Instant observedAt = obs.observedAt();
        if (obs.category() == AlertCategory.FIRE_SAFETY
                && (obs.sourceType() == AlertSourceType.SMOKE_SENSOR || obs.sourceType() == AlertSourceType.TEMPERATURE_SENSOR)
                && Instant.now().isAfter(observedAt.plus(settings.getSensorMaxAge()))) {
            log.info("AlertEngine skipped stale sensor sample {}", obs.observationKey());
            return new AlertEngineResult(null, "NORMAL", false, false, false, true, "UNKNOWN", null);
        }

        var pose = poses.nearest(obs.robotId(), observedAt).orElse(null);
        LocationResolution location = zones.resolve(houseId, obs.robotId(), observedAt, pose);

        return switch (obs.category()) {
            case FIRE_SAFETY -> acceptFire(robot, houseId, obs, location);
            case INTRUSION -> acceptIntrusion(robot, houseId, obs, location);
            case ENVIRONMENTAL -> acceptEnvironmental(robot, houseId, obs, location);
        };
    }

    private AlertEngineResult acceptFire(Robot robot, Long houseId, AlertObservation obs, LocationResolution location) {
        boolean ai = obs.sourceType() == AlertSourceType.AI_FIRE || flagFromOpen(houseId, location, true, false, false);
        boolean smoke = obs.sourceType() == AlertSourceType.SMOKE_SENSOR || flagFromOpen(houseId, location, false, true, false);
        boolean temp = obs.sourceType() == AlertSourceType.TEMPERATURE_SENSOR || flagFromOpen(houseId, location, false, false, true);
        if (obs.sourceType() == AlertSourceType.AI_FIRE) ai = true;
        if (obs.sourceType() == AlertSourceType.SMOKE_SENSOR) smoke = true;
        if (obs.sourceType() == AlertSourceType.TEMPERATURE_SENSOR) temp = true;

        String matrixSeverity = FireSeverityMatrix.severity(ai, smoke, temp);
        if (obs.sensorSeverityHint() != null
                && FireSeverityMatrix.rank(obs.sensorSeverityHint()) > FireSeverityMatrix.rank(matrixSeverity)) {
            matrixSeverity = obs.sensorSeverityHint().toUpperCase();
        }
        if ("NORMAL".equals(matrixSeverity)) {
            return new AlertEngineResult(null, "NORMAL", false, false, false, true,
                    location.locationStatus(), location.zoneNameSnapshot());
        }

        Instant since = Instant.now().minus(settings.getCorrelationWindow());
        List<Alert> open = location.correlationKey() == null ? List.of()
                : alerts.findOpenCorrelated(houseId, AlertCategory.FIRE_SAFETY.name(), location.correlationKey(), since);

        Alert target = open.isEmpty() ? null : open.getFirst();
        // AI fire: also merge across episodeId changes when the same robot still has an OPEN fire.
        if (target == null && obs.sourceType() == AlertSourceType.AI_FIRE) {
            var byRobot = alerts.findOpenFireForRobot(houseId, Long.toString(obs.robotId()),
                    LocalDateTime.ofInstant(since, ZoneOffset.UTC));
            if (!byRobot.isEmpty()) target = byRobot.getFirst();
        }

        if (target == null) {
            return createFireAlert(robot, houseId, obs, location, ai, smoke, temp, matrixSeverity);
        }
        return updateFireAlert(robot, houseId, target, obs, location, ai, smoke, temp, matrixSeverity);
    }

    private boolean flagFromOpen(Long houseId, LocationResolution location, boolean ai, boolean smoke, boolean temp) {
        if (location.correlationKey() == null || "UNKNOWN".equals(location.locationStatus())) return false;
        Instant since = Instant.now().minus(settings.getCorrelationWindow());
        return alerts.findOpenCorrelated(houseId, AlertCategory.FIRE_SAFETY.name(), location.correlationKey(), since)
                .stream().findFirst()
                .map(a -> (ai && a.isHasAiFire()) || (smoke && a.isHasSmoke()) || (temp && a.isHasTemperature()))
                .orElse(false);
    }

    private AlertEngineResult createFireAlert(Robot robot, Long houseId, AlertObservation obs,
                                              LocationResolution location, boolean ai, boolean smoke, boolean temp,
                                              String severity) {
        String type = ai ? "FIRE_DETECTED"
                : (smoke && temp ? "FIRE_DETECTED"
                : smoke ? (obs.alertType() != null ? obs.alertType() : "SMOKE_DETECTED")
                : (obs.alertType() != null ? obs.alertType() : "TEMPERATURE_HIGH"));
        String title = ai ? "Phát hiện dấu hiệu cháy"
                : (obs.title() != null ? obs.title() : "Cảnh báo cháy / nhiệt");
        String message = buildFireMessage(severity, location, ai, smoke, temp, obs.message());
        // Keep caller observationKey as Alert.dedupeKey so episode/live resume paths stay compatible.
        String dedupe = obs.observationKey();
        LocalDateTime cooldownUntil = obs.notificationCooldownUntil() == null
                ? LocalDateTime.ofInstant(Instant.now().plusSeconds(120), ZoneOffset.UTC)
                : LocalDateTime.ofInstant(obs.notificationCooldownUntil(), ZoneOffset.UTC);

        // Prefer correlating into an OPEN fire alert even when notification cooldown would suppress a new create.
        Instant since = Instant.now().minus(settings.getCorrelationWindow());
        List<Alert> open = location.correlationKey() == null ? List.of()
                : alerts.findOpenCorrelated(houseId, AlertCategory.FIRE_SAFETY.name(), location.correlationKey(), since);
        if (open.isEmpty() && ai) {
            open = alerts.findOpenFireForRobot(houseId, Long.toString(robot.getRobotId()),
                    LocalDateTime.ofInstant(since, ZoneOffset.UTC));
        }
        if (!open.isEmpty()) {
            return updateFireAlert(robot, houseId, open.getFirst(), obs, location, ai, smoke, temp, severity);
        }

        AlertDispatchResponse dispatch = distribution.distributeEnvironmentAlert(
                robot, type, severity, title, message, dedupe,
                obs.notificationCooldownKey(),
                LocalDateTime.ofInstant(obs.observedAt(), ZoneOffset.UTC),
                cooldownUntil,
                obs.mediaIds());
        if (dispatch == null || dispatch.alertId() == null) {
            return new AlertEngineResult(null, severity, false, false, false, true,
                    location.locationStatus(), location.zoneNameSnapshot());
        }
        Alert alert = alerts.findById(dispatch.alertId()).orElseThrow();
        // Cooldown returned an older OPEN alert: escalate in-place instead of dropping evidence.
        if (dispatch.cooldownSuppressed() && "OPEN".equals(alert.getStatus())
                && AlertCategory.FIRE_SAFETY.name().equals(alert.getCategory())) {
            return updateFireAlert(robot, houseId, alert, obs, location, ai, smoke, temp, severity);
        }
        applyLocation(alert, location, obs);
        alert.setCategory(AlertCategory.FIRE_SAFETY.name());
        alert.setRobotId(robot.getRobotId());
        alert.setHasAiFire(ai);
        alert.setHasSmoke(smoke);
        alert.setHasTemperature(temp);
        alert.setAlertType(type);
        alert.setSeverity(severity);
        alert.setTitle(title);
        alert.setMessage(message);
        alerts.save(alert);
        persistObservation(alert, obs, location);
        if (!dispatch.deduplicated()) {
            recordHistory(alert, null, severity, "Tạo sự cố FIRE_SAFETY từ " + obs.sourceType(), obs);
            // Re-publish created with location fields after snapshot applied.
            realtime.alertUpdated(alert, houseId, null, severity, "CREATED");
        }
        return new AlertEngineResult(alert.getAlertId(), severity, !dispatch.deduplicated() && !dispatch.cooldownSuppressed(),
                false, dispatch.deduplicated(), dispatch.cooldownSuppressed(),
                location.locationStatus(), location.zoneNameSnapshot());
    }

    private AlertEngineResult updateFireAlert(Robot robot, Long houseId, Alert alert, AlertObservation obs,
                                              LocationResolution location, boolean ai, boolean smoke, boolean temp,
                                              String severity) {
        String previous = alert.getSeverity();
        boolean escalated = FireSeverityMatrix.isEscalation(previous, severity);
        alert.setHasAiFire(alert.isHasAiFire() || ai);
        alert.setHasSmoke(alert.isHasSmoke() || smoke);
        alert.setHasTemperature(alert.isHasTemperature() || temp);
        alert.setLastDetectedAt(obs.observedAt());
        if (alert.isHasAiFire() && !"FIRE_DETECTED".equals(alert.getAlertType())) {
            alert.setAlertType("FIRE_DETECTED");
            alert.setTitle("Phát hiện dấu hiệu cháy");
        }
        if (escalated) {
            alert.setSeverity(severity);
            alert.setMessage(buildFireMessage(severity, location, alert.isHasAiFire(), alert.isHasSmoke(),
                    alert.isHasTemperature(), obs.message()));
        } else {
            // Append evidence note without changing severity / spamming.
            alert.setMessage(buildFireMessage(alert.getSeverity(), location, alert.isHasAiFire(),
                    alert.isHasSmoke(), alert.isHasTemperature(), obs.message()));
        }
        // Keep original location snapshot; do not overwrite first-detection pose.
        alerts.save(alert);
        persistObservation(alert, obs, location);
        if (escalated) {
            recordHistory(alert, previous, severity,
                    "Nâng cấp: " + obs.sourceType() + " — " + reasonFor(alert), obs);
            distribution.linkEvidenceToAlert(alert.getAlertId(), obs.mediaIds());
            realtime.alertUpdated(alert, houseId, previous, severity, "ESCALATED");
        } else {
            distribution.linkEvidenceToAlert(alert.getAlertId(), obs.mediaIds());
            realtime.alertUpdated(alert, houseId, previous, alert.getSeverity(), "EVIDENCE");
        }
        return new AlertEngineResult(alert.getAlertId(), alert.getSeverity(), false, escalated, false, !escalated,
                alert.getLocationStatus(), alert.getZoneNameSnapshot());
    }

    private AlertEngineResult acceptIntrusion(Robot robot, Long houseId, AlertObservation obs,
                                              LocationResolution location) {
        String severity = "HIGH";
        String dedupe = obs.observationKey();
        LocalDateTime cooldownUntil = obs.notificationCooldownUntil() == null
                ? LocalDateTime.ofInstant(Instant.now().plusSeconds(60), ZoneOffset.UTC)
                : LocalDateTime.ofInstant(obs.notificationCooldownUntil(), ZoneOffset.UTC);
        String title = obs.title() != null ? obs.title() : "Phát hiện người lạ";
        String message = zonePrefix(location) + (obs.message() != null ? obs.message()
                : "AI Face Recognition phát hiện người chưa đăng ký. Robot tiếp tục tuần tra.");
        AlertDispatchResponse dispatch = distribution.distributeEnvironmentAlert(
                robot, "UNKNOWN_PERSON", severity, title, message, dedupe,
                obs.notificationCooldownKey(),
                LocalDateTime.ofInstant(obs.observedAt(), ZoneOffset.UTC),
                cooldownUntil, obs.mediaIds());
        if (dispatch == null || dispatch.alertId() == null) {
            return new AlertEngineResult(null, severity, false, false, false, true,
                    location.locationStatus(), location.zoneNameSnapshot());
        }
        Alert alert = alerts.findById(dispatch.alertId()).orElseThrow();
        applyLocation(alert, location, obs);
        alert.setCategory(AlertCategory.INTRUSION.name());
        alert.setRobotId(robot.getRobotId());
        alert.setSeverity(severity);
        alerts.save(alert);
        persistObservation(alert, obs, location);
        if (!dispatch.deduplicated() && !dispatch.cooldownSuppressed()) {
            recordHistory(alert, null, severity, "Tạo sự cố INTRUSION từ UNKNOWN", obs);
        }
        return new AlertEngineResult(alert.getAlertId(), severity,
                !dispatch.deduplicated() && !dispatch.cooldownSuppressed(), false,
                dispatch.deduplicated(), dispatch.cooldownSuppressed(),
                location.locationStatus(), location.zoneNameSnapshot());
    }

    private AlertEngineResult acceptEnvironmental(Robot robot, Long houseId, AlertObservation obs,
                                                  LocationResolution location) {
        // Humidity / air-quality: do not fuse into FIRE_SAFETY. Keep independent env alerts.
        String severity = obs.sensorSeverityHint() != null ? obs.sensorSeverityHint() : "WARNING";
        String dedupe = obs.observationKey();
        LocalDateTime cooldownUntil = obs.notificationCooldownUntil() == null
                ? LocalDateTime.ofInstant(Instant.now().plusSeconds(600), ZoneOffset.UTC)
                : LocalDateTime.ofInstant(obs.notificationCooldownUntil(), ZoneOffset.UTC);
        String title = obs.title() != null ? obs.title() : "Cảnh báo môi trường";
        String message = zonePrefix(location) + (obs.message() != null ? obs.message() : title);
        AlertDispatchResponse dispatch = distribution.distributeEnvironmentAlert(
                robot, obs.alertType() != null ? obs.alertType() : "ENVIRONMENTAL",
                severity, title, message, dedupe, obs.notificationCooldownKey(),
                LocalDateTime.ofInstant(obs.observedAt(), ZoneOffset.UTC),
                cooldownUntil, obs.mediaIds());
        if (dispatch == null || dispatch.alertId() == null) {
            return new AlertEngineResult(null, severity, false, false, false, true,
                    location.locationStatus(), location.zoneNameSnapshot());
        }
        Alert alert = alerts.findById(dispatch.alertId()).orElseThrow();
        applyLocation(alert, location, obs);
        alert.setCategory(AlertCategory.ENVIRONMENTAL.name());
        alert.setRobotId(robot.getRobotId());
        alerts.save(alert);
        persistObservation(alert, obs, location);
        if (!dispatch.deduplicated() && !dispatch.cooldownSuppressed()) {
            recordHistory(alert, null, severity, "Tạo sự cố ENVIRONMENTAL từ " + obs.sourceType(), obs);
        }
        return new AlertEngineResult(alert.getAlertId(), severity,
                !dispatch.deduplicated() && !dispatch.cooldownSuppressed(), false,
                dispatch.deduplicated(), dispatch.cooldownSuppressed(),
                location.locationStatus(), location.zoneNameSnapshot());
    }

    private void applyLocation(Alert alert, LocationResolution location, AlertObservation obs) {
        if (alert.getFirstDetectedAt() == null) {
            alert.setFirstDetectedAt(obs.observedAt());
            alert.setObservationTimestamp(obs.observedAt());
            alert.setMapId(location.mapId());
            alert.setMapVersion(location.mapVersion());
            alert.setZone(location.zone());
            alert.setZoneNameSnapshot(location.zoneNameSnapshot());
            alert.setPositionX(location.positionX());
            alert.setPositionY(location.positionY());
            alert.setRobotYaw(location.robotYaw());
            alert.setPoseTimestamp(location.poseTimestamp());
            alert.setLocationStatus(location.locationStatus());
            alert.setLocationSource(location.locationSource());
            alert.setCorrelationKey(location.correlationKey());
        }
        alert.setLastDetectedAt(obs.observedAt());
    }

    private void persistObservation(Alert alert, AlertObservation obs, LocationResolution location) {
        try {
            AlertObservationEntity row = new AlertObservationEntity();
            row.setAlert(alert);
            row.setObservationKey(obs.observationKey());
            row.setSourceType(obs.sourceType().name());
            row.setObservedValue(obs.observedValue());
            row.setUnit(obs.unit());
            row.setThresholdValue(obs.thresholdValue());
            row.setConfidence(obs.confidence());
            row.setObservedAt(obs.observedAt());
            row.setZoneId(location.zone() == null ? null : location.zone().getZoneId());
            row.setZoneNameSnapshot(location.zoneNameSnapshot());
            row.setPositionX(location.positionX());
            row.setPositionY(location.positionY());
            row.setLocationStatus(location.locationStatus());
            if (!obs.mediaIds().isEmpty()) row.setMediaId(obs.mediaIds().getFirst());
            observations.save(row);
        } catch (DataIntegrityViolationException duplicate) {
            // idempotent
        }
    }

    private void recordHistory(Alert alert, String previous, String next, String reason, AlertObservation obs) {
        AlertSeverityHistory row = new AlertSeverityHistory();
        row.setAlert(alert);
        row.setPreviousSeverity(previous);
        row.setNewSeverity(next);
        row.setReason(reason);
        row.setSourceType(obs.sourceType().name());
        row.setObservationKey(obs.observationKey());
        row.setChangedAt(Instant.now());
        history.save(row);
    }

    private static String reasonFor(Alert alert) {
        StringBuilder sb = new StringBuilder();
        if (alert.isHasAiFire()) sb.append("AI lửa");
        if (alert.isHasSmoke()) sb.append(sb.isEmpty() ? "" : " + ").append("khói");
        if (alert.isHasTemperature()) sb.append(sb.isEmpty() ? "" : " + ").append("nhiệt độ");
        return sb.isEmpty() ? "bằng chứng mới" : sb.toString();
    }

    private static String buildFireMessage(String severity, LocationResolution location,
                                           boolean ai, boolean smoke, boolean temp, String detail) {
        StringBuilder sb = new StringBuilder(zonePrefix(location));
        sb.append("Mức độ: ").append(severity).append(". ");
        sb.append("Nguồn: ");
        boolean first = true;
        if (ai) { sb.append("AI Camera"); first = false; }
        if (smoke) { sb.append(first ? "" : " + ").append("Sensor khói"); first = false; }
        if (temp) { sb.append(first ? "" : " + ").append("Sensor nhiệt độ"); }
        if (first) sb.append("không xác định");
        sb.append('.');
        if (detail != null && !detail.isBlank()) sb.append(' ').append(detail);
        return sb.toString();
    }

    private static String zonePrefix(LocationResolution location) {
        if (location == null) return "Khu vực robot ghi nhận: chưa xác định. ";
        return switch (location.locationStatus()) {
            case "RESOLVED" -> "Khu vực robot ghi nhận: " + location.zoneNameSnapshot() + ". ";
            case "UNNAMED" -> "Khu vực robot ghi nhận: khu vực chưa được đặt tên. ";
            default -> "Khu vực robot ghi nhận: chưa xác định. ";
        };
    }
}
