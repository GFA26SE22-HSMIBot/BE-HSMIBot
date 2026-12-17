package com.hsmibot.house.service;

import com.hsmibot.house.dto.NavigationSpeedDtos.View;
import com.hsmibot.house.dto.NavigationSpeedDtos.Write;
import com.hsmibot.house.entity.HouseNavigationSpeed;
import com.hsmibot.house.repository.HouseNavigationSpeedRepository;
import com.hsmibot.mission.route.NavigationPolicySettings;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;

import static com.hsmibot.house.service.HouseAccess.error;

/** House mission speeds. Missing config keeps the historical 0.20/0.50 and 0.15/0.50 defaults. */
@Service
public class HouseNavigationSpeedService {
    public static final double LINEAR_MIN = 0.05, LINEAR_MAX = 0.25;
    public static final double ANGULAR_MIN = 0.10, ANGULAR_MAX = 0.50;
    /** Current Robot refuses a SPEED zone angular limit below this until it can enforce rotation. */
    public static final double ROBOT_ZONE_ANGULAR_FLOOR = 0.50;

    public record Speeds(double normalMaxLinear, double normalMaxAngular,
                         double restrictedMaxLinear, double restrictedMaxAngular) {}

    private final HouseAccess access;
    private final HouseNavigationSpeedRepository speeds;
    private final NavigationPolicySettings defaults;

    public HouseNavigationSpeedService(HouseAccess access, HouseNavigationSpeedRepository speeds,
                                       NavigationPolicySettings defaults) {
        this.access = access;
        this.speeds = speeds;
        this.defaults = defaults;
    }

    @Transactional(readOnly = true)
    public View get(Long accountId, Long houseId) {
        access.member(accountId, houseId);
        return view(houseId, resolve(houseId));
    }

    @Transactional
    public View update(Long accountId, Long houseId, Write request) {
        access.lock(houseId);
        access.owner(accountId, houseId);
        validate(request);
        var row = speeds.findById(houseId).orElseGet(HouseNavigationSpeed::new);
        row.setHouseId(houseId);
        row.setNormalMaxLinear(request.normalMaxLinear());
        row.setNormalMaxAngular(request.normalMaxAngular());
        row.setRestrictedMaxLinear(request.restrictedMaxLinear());
        row.setRestrictedMaxAngular(request.restrictedMaxAngular());
        row.setUpdatedAt(Instant.now());
        speeds.save(row);
        return view(houseId, resolve(houseId));
    }

    @Transactional(readOnly = true)
    public Speeds resolve(Long houseId) {
        return speeds.findById(houseId)
                .map(row -> new Speeds(row.getNormalMaxLinear(), row.getNormalMaxAngular(),
                        row.getRestrictedMaxLinear(), row.getRestrictedMaxAngular()))
                .orElseGet(() -> new Speeds(defaults.getNormalMaxLinear(), defaults.getNormalMaxAngular(),
                        defaults.getRestrictedMaxLinear(), defaults.getRestrictedMaxAngular()));
    }

    /** Command linear speed: min(step preference, house unrestricted, hardware 0.25). */
    public double commandLinear(Long houseId, Double stepMaxSpeed) {
        double house = resolve(houseId).normalMaxLinear();
        double requested = stepMaxSpeed == null ? house : stepMaxSpeed;
        return Math.min(Math.min(requested, house), LINEAR_MAX);
    }

    public void applyCommandLimits(ObjectNode input, Long houseId, Double stepMaxSpeed) {
        var current = resolve(houseId);
        input.put("max_speed", commandLinear(houseId, stepMaxSpeed));
        if (defaults.isSendMaxAngular()) input.put("max_angular", current.normalMaxAngular());
        if (input.has("speed_zones") && input.get("speed_zones").isArray())
            clampWireZones((ArrayNode) input.get("speed_zones"));
    }

    public ArrayNode wireZones(ArrayNode zones) {
        if (zones == null) return null;
        clampWireZones(zones);
        return zones;
    }

    private void clampWireZones(ArrayNode zones) {
        if (defaults.isSendMaxAngular()) return;
        for (var zone : zones) {
            if (zone instanceof ObjectNode object && object.path("max_angular").asDouble() < ROBOT_ZONE_ANGULAR_FLOOR)
                object.put("max_angular", ROBOT_ZONE_ANGULAR_FLOOR);
        }
    }

    private View view(Long houseId, Speeds value) {
        return new View(houseId, value.normalMaxLinear(), value.normalMaxAngular(),
                value.restrictedMaxLinear(), value.restrictedMaxAngular());
    }

    static void validate(Write request) {
        if (request == null) throw error(400, "INVALID_NAVIGATION_SPEED", "Cần đủ bốn giá trị tốc độ.");
        range("normalMaxLinear", request.normalMaxLinear(), LINEAR_MIN, LINEAR_MAX, "m/s");
        range("normalMaxAngular", request.normalMaxAngular(), ANGULAR_MIN, ANGULAR_MAX, "rad/s");
        range("restrictedMaxLinear", request.restrictedMaxLinear(), LINEAR_MIN, LINEAR_MAX, "m/s");
        range("restrictedMaxAngular", request.restrictedMaxAngular(), ANGULAR_MIN, ANGULAR_MAX, "rad/s");
        if (request.restrictedMaxLinear() > request.normalMaxLinear())
            throw error(400, "INVALID_NAVIGATION_SPEED", "Tốc độ di chuyển khu vực giới hạn không được cao hơn khu vực thường.");
        if (request.restrictedMaxAngular() > request.normalMaxAngular())
            throw error(400, "INVALID_NAVIGATION_SPEED", "Tốc độ xoay khu vực giới hạn không được cao hơn khu vực thường.");
    }

    private static void range(String field, Double value, double min, double max, String unit) {
        if (value == null || !Double.isFinite(value) || value < min || value > max)
            throw error(400, "INVALID_NAVIGATION_SPEED",
                    field + " phải trong " + min + "–" + max + " " + unit + ".");
    }
}
