package com.hsmibot.mapping.service;

import com.hsmibot.house.entity.House;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.mapping.dto.MappingDtos.ActivationPending;
import com.hsmibot.mapping.dto.MappingDtos.ActivationView;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.repository.MapRepository;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.navigation.LocalizationService;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.robot.service.RobotModeGuard;
import com.hsmibot.robot.service.RobotTelemetryService;
import com.hsmibot.robot.service.TeleopService;
import com.hsmibot.workflow.mqtt.MqttSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;
import static com.hsmibot.house.service.HouseAccess.error;

/**
 * Changes the House Active Map only after the Robot confirms it: APPLY_MAP {name, imageSha256} through the shared
 * OPERATION registry, then telemetry {@code mode} with the same requestId, MAP_APPLIED and the same map name and
 * hash. A failure code, a rejected ACK or no confirmation within the timeout leaves the Active Map unchanged.
 * Pending requests live in memory only: after a Backend restart nothing is pending and nothing changes.
 */
@Service
public class MapActivationService {
    private static final Logger log = LoggerFactory.getLogger(MapActivationService.class);
    public static final String APPLIED = "MAP_APPLIED";
    private static final List<String> BUSY = Stream.concat(Stream.of("QUEUED"), MissionExecutionService.EXECUTING.stream()).toList();

    /** The latest activation of one House; status PENDING, CONFIRMED, FAILED or EXPIRED. */
    private record Request(Long houseId, Long robotId, Long mapId, String requestId, Instant sentAt, String status, String code) {
        Request with(String status, String code) { return new Request(houseId, robotId, mapId, requestId, sentAt, status, code); }
    }
    /** The outcome of activate/rollback: {@code requestId} null when the Map was set directly (House without a Robot). */
    public record Result(ActivationView view, String requestId) {}

    private final HouseAccess access; private final MapRepository maps; private final RobotRepository robots;
    private final MissionRepository missions; private final TeleopService teleop; private final RobotModeGuard modes;
    private final RobotTelemetryService telemetry; private final LocalizationService operations; private final ActiveMaps activeMaps;
    private final MqttSettings mqtt; private final JsonMapper json; private final Clock clock; private final TransactionTemplate tx;
    private final Duration timeout;
    private final ApplicationEventPublisher events;
    private final Map<Long, Request> latest = new HashMap<>();

    public MapActivationService(HouseAccess access, MapRepository maps, RobotRepository robots, MissionRepository missions,
            TeleopService teleop, RobotModeGuard modes, RobotTelemetryService telemetry, LocalizationService operations,
            ActiveMaps activeMaps, MqttSettings mqtt, JsonMapper json, Clock clock, PlatformTransactionManager manager,
            ApplicationEventPublisher events,
            @Value("${app.mapping.activation-timeout-seconds:300}") long timeoutSeconds) {
        this.access = access; this.maps = maps; this.robots = robots; this.missions = missions; this.teleop = teleop;
        this.modes = modes; this.telemetry = telemetry; this.operations = operations; this.activeMaps = activeMaps;
        this.mqtt = mqtt; this.json = json; this.clock = clock; this.tx = new TransactionTemplate(manager);
        this.events = events;
        this.timeout = Duration.ofSeconds(timeoutSeconds);
    }

    @Transactional
    public Result activate(Long accountId, Long houseId, Long mapId) {
        var house = access.lock(houseId); access.owner(accountId, houseId);
        if (mapId == null || mapId <= 0) throw error(400, "INVALID_REQUEST", "ID phải là số dương.");
        var map = maps.findByMapIdAndHouseHouseId(mapId, houseId).orElseThrow(() -> error(404, "MAP_NOT_FOUND", "Map không thuộc House."));
        return apply(house, map);
    }

    /** Activates previous_active_map_id through the same gates and confirmation. */
    @Transactional
    public Result rollback(Long accountId, Long houseId) {
        var house = access.lock(houseId); access.owner(accountId, houseId);
        var previous = house.getPreviousActiveMapId() == null ? null : maps.findByMapIdAndHouseHouseId(house.getPreviousActiveMapId(), houseId).orElse(null);
        if (previous == null) throw error(409, "NO_PREVIOUS_MAP", "House không có Map trước đó để quay lại.");
        return apply(house, previous);
    }

    /** Activation by robotMapKey, for the robot-scoped Mapping Studio paths. */
    @Transactional
    public Result activateKey(Long accountId, Long houseId, String robotMapKey) {
        var house = access.lock(houseId); access.owner(accountId, houseId);
        var map = maps.findByHouseHouseIdAndRobotMapKey(houseId, robotMapKey)
                .orElseThrow(() -> error(409, "MAP_NOT_FOUND", "House chưa đăng ký map này; hãy đăng ký bundle hoặc import trước."));
        return apply(house, map);
    }

    @Transactional(readOnly = true)
    public ActivationView view(Long accountId, Long houseId) {
        return view(access.member(accountId, houseId).getHouse());
    }

    private Result apply(House house, RobotMap map) {
        Long houseId = house.getHouseId();
        if (!"READY".equals(map.getStatus())) throw error(409, "MAP_NOT_READY", "Chỉ Map READY mới được kích hoạt.");
        String sha = activeMaps.imageSha256(map);
        if (sha == null) throw error(409, "MAP_HASH_UNKNOWN", "Chưa xác định được SHA-256 của file bản đồ; không thể kích hoạt an toàn.");
        if (pending(houseId) != null) throw error(409, "ACTIVATION_PENDING", "House đang chờ Robot xác nhận một lần kích hoạt Map.");
        var houseRobots = robots.findByHouseHouseIdOrderByRobotId(houseId);
        // No Robot to confirm anything: the Map only becomes the House's working Map in the Backend.
        if (houseRobots.isEmpty()) {
            if (Objects.equals(house.getActiveMapId(), map.getMapId()))
                throw error(409, "MAP_ALREADY_ACTIVE", "Map đã là Map đang dùng của House.");
            switchActive(house, map.getMapId());
            return new Result(view(house), null);
        }
        for (var r : houseRobots)
            if (missions.existsByRobotRobotIdAndStatusIn(r.getRobotId(), BUSY))
                throw error(409, "ROBOT_BUSY", "Robot của House đang có Mission chờ, đang chạy hoặc chưa rõ kết quả.");
        Long robotId = mqtt.isEnabled() ? mqtt.getRobotDatabaseId() : null;
        if (robotId == null || houseRobots.stream().noneMatch(r -> r.getRobotId().equals(robotId)))
            throw error(503, "ROBOT_OPERATION_UNAVAILABLE", "Kênh MQTT tới Robot của House chưa sẵn sàng.");
        // Already the House Active Map: refuse unless live telemetry proves the Robot is on another map/hash,
        // so OWNER can re-send APPLY_MAP after registry drift (e.g. git reset restored the default map).
        if (Objects.equals(house.getActiveMapId(), map.getMapId()) && !robotNeedsResync(robotId, map, sha))
            throw error(409, "MAP_ALREADY_ACTIVE", "Map đã là Map đang dùng của House.");
        if (teleop.controlActive(robotId)) throw error(409, "TELEOP_ACTIVE", "Robot đang được điều khiển Teleop.");
        modes.requireNavigation(robotId);
        var params = json.createObjectNode().put("name", map.getRobotMapKey()).put("imageSha256", sha);
        synchronized (this) {
            if (pending(houseId) != null) throw error(409, "ACTIVATION_PENDING", "House đang chờ Robot xác nhận một lần kích hoạt Map.");
            var sent = operations.publish(houseId, robotId, "APPLY_MAP", params);
            latest.put(houseId, new Request(houseId, robotId, map.getMapId(), sent.requestId(), sent.sentAt(), "PENDING", null));
            return new Result(view(house), sent.requestId());
        }
    }

    /** True when a live mode sample names a different map or PGM hash than the candidate Active Map. */
    private boolean robotNeedsResync(Long robotId, RobotMap map, String sha) {
        var mode = telemetry.liveMode(robotId);
        if (mode == null || mode.activeMap() == null) return false;
        if (!map.getRobotMapKey().equals(mode.activeMap())) return true;
        return mode.activeMapSha256() != null && !mode.activeMapSha256().equals(sha);
    }

    /** Idempotent: a repeated confirming sample finds the request already CONFIRMED and changes nothing. */
    @EventListener
    public void observed(RobotTelemetryService.ModeObserved event) {
        var mode = event.mode();
        if (mode == null || mode.lastRequestId() == null || mode.lastResult() == null) return;
        Request request;
        synchronized (this) {
            request = latest.values().stream().filter(r -> r.robotId().equals(event.robotId()) && r.requestId().equals(mode.lastRequestId()))
                    .findFirst().map(this::current).orElse(null);
        }
        if (request == null || !"PENDING".equals(request.status())) return;
        if (!APPLIED.equals(mode.lastResult())) { settle(request, "FAILED", mode.lastResult()); return; }
        try {
            String outcome = tx.execute(status -> {
                var house = access.lock(request.houseId());
                var map = maps.findByMapIdAndHouseHouseId(request.mapId(), request.houseId()).orElse(null);
                if (map == null || !map.getRobotMapKey().equals(mode.activeMap()) || map.getImageSha256() == null
                        || !map.getImageSha256().equals(mode.activeMapSha256())) return "ROBOT_MAP_MISMATCH";
                synchronized (this) {
                    if (!"PENDING".equals(current(request).status())) return null;
                    switchActive(house, map.getMapId());
                }
                return APPLIED;
            });
            if (outcome != null) settle(request, APPLIED.equals(outcome) ? "CONFIRMED" : "FAILED", outcome);
        } catch (RuntimeException e) {
            // The next sample with the same requestId retries; the Active Map is unchanged meanwhile.
            log.warn("Map activation confirmation deferred ({})", e.getClass().getSimpleName());
        }
    }

    private void switchActive(House house, Long mapId) {
        Long old = house.getActiveMapId();
        if (Objects.equals(old, mapId)) return;
        if (old != null) house.setPreviousActiveMapId(old);
        else if (Objects.equals(house.getPreviousActiveMapId(), mapId)) house.setPreviousActiveMapId(null);
        house.setActiveMapId(mapId);
        events.publishEvent(new MapLayoutChanged(house.getHouseId()));
    }

    private synchronized void settle(Request request, String status, String code) {
        var stored = latest.get(request.houseId());
        if (stored != null && stored.requestId().equals(request.requestId()) && "PENDING".equals(current(stored).status()))
            latest.put(request.houseId(), stored.with(status, code));
    }

    private synchronized Request pending(Long houseId) {
        var r = latest.get(houseId);
        return r != null && "PENDING".equals(current(r).status()) ? r : null;
    }

    /** Applies the lazy transitions: a rejected OPERATION_ACK fails the request; the timeout expires it. Holds the monitor. */
    private Request current(Request r) {
        if (!"PENDING".equals(r.status())) return r;
        var ack = operations.find(r.requestId()).orElse(null);
        Request next = r;
        if (ack != null && "REJECTED".equals(ack.status())) next = r.with("FAILED", ack.code());
        else if (!clock.instant().isBefore(r.sentAt().plus(timeout))) next = r.with("EXPIRED", null);
        if (next != r) latest.put(r.houseId(), next);
        return next;
    }

    private ActivationView view(House house) {
        Request request;
        synchronized (this) { request = latest.get(house.getHouseId()); if (request != null) request = current(request); }
        ActivationPending pending = null;
        if (request != null) {
            String code = request.code();
            if (code == null) code = operations.find(request.requestId()).map(v -> v.code()).orElse(null);
            pending = new ActivationPending(request.mapId(), request.requestId(), request.status(), code, request.sentAt());
        }
        Long robotId = mqtt.isEnabled() ? mqtt.getRobotDatabaseId() : null;
        var mode = robotId != null && robots.findByRobotIdAndHouseHouseId(robotId, house.getHouseId()).isPresent() ? telemetry.liveMode(robotId) : null;
        String robotMap = mode == null ? null : mode.activeMap(), robotSha = mode == null ? null : mode.activeMapSha256();
        var active = house.getActiveMapId() == null ? null : maps.findByMapIdAndHouseHouseId(house.getActiveMapId(), house.getHouseId()).orElse(null);
        boolean consistent = active != null && robotMap != null && robotMap.equals(active.getRobotMapKey())
                && (robotSha == null || active.getImageSha256() == null || robotSha.equals(active.getImageSha256()));
        return new ActivationView(house.getActiveMapId(), house.getPreviousActiveMapId(), pending, robotMap, robotSha, consistent);
    }
}
