package com.hsmibot.mission.emergency;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.alert.service.AlertService;
import com.hsmibot.house.service.HouseAccess;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Set;

/** Phase 4: OWNER-only FIRE resolve; triggers automatic resume when gates pass. */
@Service
public class FireEmergencyResolveService {
    private static final Set<String> FIRE_OPEN = Set.of("OPEN", "ACKNOWLEDGED");

    private final AlertRepository alerts;
    private final HouseAccess access;
    private final FireEmergencyResumeService resume;

    public FireEmergencyResolveService(AlertRepository alerts, HouseAccess access,
                                       FireEmergencyResumeService resume) {
        this.alerts = alerts;
        this.access = access;
        this.resume = resume;
    }

    @Transactional
    public Alert resolveFire(Long accountId, Long alertId) {
        var alert = alerts.findById(alertId)
                .orElseThrow(() -> new AlertService.ResourceNotFoundException("Alert not found"));
        Long houseId = houseId(alert);
        access.owner(accountId, houseId);
        if (!isFireEmergency(alert))
            throw HouseAccess.error(409, "ALERT_RESOLVE_NOT_FIRE", "Chỉ được resolve cảnh báo cháy.");
        boolean alreadyResolved = "RESOLVED".equals(alert.getStatus());
        if (!alreadyResolved) {
            alert.setStatus("RESOLVED");
            alert.setResolvedAt(LocalDateTime.now(ZoneOffset.UTC));
            alerts.save(alert);
        }
        resume.afterFireResolved(alert, alreadyResolved);
        return alert;
    }

    static boolean isFireEmergency(Alert alert) {
        if (alert == null) return false;
        return alert.isHasAiFire()
                || "FIRE_DETECTED".equals(alert.getAlertType())
                || "FIRE_SAFETY".equals(alert.getCategory());
    }

    static Long houseId(Alert alert) {
        if (alert.getHouse() != null) return alert.getHouse().getHouseId();
        if (alert.getZone() != null && alert.getZone().getMap() != null
                && alert.getZone().getMap().getHouse() != null)
            return alert.getZone().getMap().getHouse().getHouseId();
        throw new AlertService.ResourceNotFoundException("Alert has no house reference");
    }

    static boolean openFireForRobotInHouse(AlertRepository alerts, Long robotId, Long houseId, Long excludeAlertId) {
        if (robotId == null) return false;
        return alerts.findOpenFireEmergencyByRobotId(robotId).stream()
                .filter(a -> FIRE_OPEN.contains(a.getStatus()))
                .filter(a -> excludeAlertId == null || !Objects.equals(a.getAlertId(), excludeAlertId))
                .anyMatch(a -> houseId == null || (a.getHouse() != null
                        && Objects.equals(a.getHouse().getHouseId(), houseId)));
    }
}
