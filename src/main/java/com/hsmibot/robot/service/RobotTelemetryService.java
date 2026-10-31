package com.hsmibot.robot.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.entity.Telemetry;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.robot.repository.TelemetryRepository;
import com.hsmibot.workflow.mqtt.MqttContract;
import com.hsmibot.workflow.mqtt.MqttSettings;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;

/**
 * Display-only robot state from MQTT telemetry. Latest values live in memory; the robot row is
 * written at most every persist interval and a history row every history interval, so a 1 Hz
 * stream cannot exhaust the small database pool. Nothing here grants execution authority.
 */
@Service
public class RobotTelemetryService {
    @Schema(name="RobotPose") public record Pose(
            @Schema(description="Luôn là map.",example="map") String frameId,
            @Schema(description="Mét, frame map.",example="1.25") double x,
            @Schema(description="Mét, frame map.",example="-0.4") double y,
            @Schema(description="Radian, -pi..pi.",example="1.57") double yaw,
            @Schema(description="Tuổi pose khi robot gửi (ms); null nếu lấy từ database.",example="120",nullable=true) Integer ageMs) {}
    @Schema(name="RobotNavigationState") public record Navigation(
            @Schema(description="Cầu nối motor đang giữ lease thực thi.",example="false") boolean armed,
            @Schema(description="Cầu nối motor đã khóa lỗi; cần kiểm tra trước lần chạy tiếp.",example="false") boolean faulted,
            @Schema(description="Đồ thị ROS FULL đúng chủ sở hữu.",example="true") boolean graphReady) {}
    @Schema(name="RobotPlanPoint") public record PlanPoint(
            @Schema(description="Mét, frame map.",example="1.3") double x,
            @Schema(description="Mét, frame map.",example="-0.2") double y) {}
    @Schema(name="RobotPlan") public record Plan(
            @Schema(description="Luôn là map.",example="map") String frameId,
            @Schema(description="Tuổi đường đi khi robot gửi (ms).",example="300") int ageMs,
            @Schema(description="Đường Nav2 toàn cục đã rút gọn (2..32 điểm, từ vị trí robot tới đích).") List<PlanPoint> points) {}
    @Schema(name="RobotStatus") public record Status(
            @Schema(example="5") Long robotId,
            @Schema(description="Nhận telemetry trong cửa sổ online gần nhất.",example="true") boolean online,
            @Schema(description="MQTT: telemetry trong bộ nhớ; DATABASE: giá trị lưu gần nhất.",allowableValues={"MQTT","DATABASE"},example="MQTT") String source,
            @Schema(description="Thời điểm Backend nhận telemetry gần nhất (UTC).",nullable=true) Instant lastSeenAt,
            @Schema(description="Thời điểm robot gửi (UTC), theo đồng hồ robot.",nullable=true) Instant sentAt,
            @Schema(nullable=true) Pose pose,
            @Schema(description="Điện áp pin thô (mV).",example="7900",nullable=true) Integer batteryMillivolts,
            @Schema(description="Điện áp pin (V).",example="7.90",nullable=true) BigDecimal batteryVoltage,
            @Schema(description="Phần trăm ước lượng; null nếu chưa cấu hình dải mV.",example="72.50",nullable=true) BigDecimal batteryLevel,
            @Schema(nullable=true) Navigation navigation,
            @Schema(description="Đường Nav2 đang đi; null khi robot không có đường mới (đứng yên, đã tới đích) hoặc offline.",nullable=true) Plan plan) {}
    private record Snapshot(String bootId, long sequence, Instant sentAt, Instant receivedAt, Pose pose,
                            Integer batteryMillivolts, Navigation navigation, Plan plan) {}

    private static final Logger log = LoggerFactory.getLogger(RobotTelemetryService.class);
    private final MqttSettings settings;
    private final MqttContract contract;
    private final RobotRepository robots;
    private final TelemetryRepository history;
    private final HouseAccess access;
    private final TransactionTemplate tx;
    private final com.hsmibot.realtime.HouseRealtimePublisher realtime;
    private final Map<Long, Snapshot> latest = new ConcurrentHashMap<>();
    private final Map<Long, Long> houses = new ConcurrentHashMap<>();
    private final Map<Long, Instant> persisted = new ConcurrentHashMap<>();
    private final Map<Long, Instant> recorded = new ConcurrentHashMap<>();
    private final Set<Long> offline = ConcurrentHashMap.newKeySet();
    private volatile boolean reconciled;
    private volatile long nextRejectLog;
    // Database work stays off the MQTT callback thread; bounded so a slow DB drops old samples.
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(16), r -> { var t = new Thread(r, "robot-telemetry"); t.setDaemon(true); return t; },
            new ThreadPoolExecutor.DiscardOldestPolicy());

    public RobotTelemetryService(MqttSettings settings, MqttContract contract, RobotRepository robots,
            TelemetryRepository history, HouseAccess access, PlatformTransactionManager tm,
            com.hsmibot.realtime.HouseRealtimePublisher realtime) {
        this.settings=settings; this.contract=contract; this.robots=robots; this.history=history; this.access=access; this.tx=new TransactionTemplate(tm);
        this.realtime=realtime;
    }

    public void accept(byte[] payload, boolean retained) {
        final JsonNode n;
        try {
            if (retained) throw MqttContract.invalid();
            n = contract.telemetry(payload);
        } catch (ApiException e) {
            long now = System.nanoTime();
            if (now - nextRejectLog >= 0) { nextRejectLog = now + TimeUnit.SECONDS.toNanos(30); log.warn("MQTT telemetry rejected ({})", e.code()); }
            return;
        }
        Long robotId = settings.getRobotDatabaseId();
        if (robotId == null) return;
        var snapshot = snapshot(n, Instant.now());
        var prior = latest.get(robotId);
        // A restarted robot has a new bootId; within one boot only newer sequences count.
        if (prior != null && prior.bootId().equals(snapshot.bootId()) && snapshot.sequence() <= prior.sequence()) return;
        latest.put(robotId, snapshot);
        worker.execute(() -> {
            record(robotId, snapshot);
            Long houseId = houses.get(robotId);
            if (houseId == null) return;
            Status view = view(robotId, snapshot, true);
            realtime.robot(houseId, view, "robot.telemetry.updated");
            if (snapshot.pose() != null) realtime.robot(houseId, view, "robot.position.updated");
            boolean statusChanged = prior == null
                    || navChanged(prior.navigation(), snapshot.navigation());
            if (statusChanged) realtime.robot(houseId, view, "robot.status.changed");
        });
    }

    @Transactional(readOnly=true)
    public Status status(Long accountId, Long robotId) {
        var robot = robots.findById(robotId).filter(r -> r.getHouse() != null)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ROBOT_NOT_FOUND", "Không tìm thấy robot."));
        access.member(accountId, robot.getHouse().getHouseId());
        return status(robot);
    }

    @Transactional(readOnly=true)
    public List<Status> houseStatus(Long accountId, Long houseId) {
        access.member(accountId, houseId);
        return robots.findByHouseHouseIdOrderByRobotId(houseId).stream().map(this::status).toList();
    }

    private Status status(Robot robot) {
        var s = latest.get(robot.getRobotId());
        if (s != null) return view(robot.getRobotId(), s, online(s));
        Pose pose = robot.getLastPositionX() == null || robot.getLastPositionY() == null ? null
                : new Pose("map", robot.getLastPositionX().doubleValue(), robot.getLastPositionY().doubleValue(),
                        robot.getLastOrientation() == null ? 0 : robot.getLastOrientation().doubleValue(), null);
        Instant seen = robot.getLastSeenAt() == null ? null : robot.getLastSeenAt().atZone(ZoneOffset.UTC).toInstant();
        return new Status(robot.getRobotId(), false, "DATABASE", seen, null, pose, null, robot.getBatteryVoltage(),
                robot.getBatteryLevel(), null, null);
    }

    @Scheduled(fixedDelayString="${app.robot.mqtt.telemetry-sweep-ms:1000}")
    public void sweep() {
        if (!settings.isEnabled() || settings.getRobotDatabaseId() == null) return;
        var cutoff = Instant.now().minusSeconds(settings.getTelemetryOnlineSeconds());
        if (!reconciled) {
            // A row left ONLINE by a previous Backend process must not look alive without telemetry.
            reconciled = true;
            Long robotId = settings.getRobotDatabaseId();
            worker.execute(() -> markOffline(robotId, cutoff));
        }
        for (var e : latest.entrySet())
            if (e.getValue().receivedAt().isBefore(cutoff) && offline.add(e.getKey())) worker.execute(() -> markOffline(e.getKey(), cutoff));
    }

    private void record(Long robotId, Snapshot s) {
        try {
            var now = s.receivedAt();
            boolean returned = offline.remove(robotId) || !houses.containsKey(robotId);
            boolean persist = returned || due(persisted, robotId, now, settings.getTelemetryPersistSeconds());
            boolean keep = due(recorded, robotId, now, settings.getTelemetryHistorySeconds());
            if (persist || keep) tx.executeWithoutResult(status -> {
                var robot = robots.findById(robotId).orElse(null);
                if (robot == null) return;
                if (robot.getHouse() != null) houses.put(robotId, robot.getHouse().getHouseId());
                if (persist) { apply(robot, s); persisted.put(robotId, now); }
                if (keep) { history.save(row(robot, s)); recorded.put(robotId, now); }
            });
        } catch (RuntimeException e) {
            log.warn("Robot telemetry persistence deferred ({})", e.getClass().getSimpleName());
        }
    }

    private void markOffline(Long robotId, Instant cutoff) {
        try {
            var s = latest.get(robotId);
            if (s != null && !s.receivedAt().isBefore(cutoff)) { offline.remove(robotId); return; }
            tx.executeWithoutResult(status -> robots.findById(robotId).ifPresent(robot -> {
                if (robot.getHouse() != null) houses.put(robotId, robot.getHouse().getHouseId());
                var seen = robot.getLastSeenAt() == null ? null : robot.getLastSeenAt().atZone(ZoneOffset.UTC).toInstant();
                if ("ONLINE".equals(robot.getStatus()) && (seen == null || seen.isBefore(cutoff) || s != null)) robot.setStatus("OFFLINE");
                Long houseId = robot.getHouse() == null ? null : robot.getHouse().getHouseId();
                if (houseId != null && s != null) realtime.robot(houseId, view(robotId, s, false), "robot.status.changed");
            }));
        } catch (RuntimeException e) {
            log.warn("Robot offline transition deferred ({})", e.getClass().getSimpleName());
        }
    }

    private void apply(Robot robot, Snapshot s) {
        robot.setLastSeenAt(LocalDateTime.ofInstant(s.receivedAt(), ZoneOffset.UTC));
        // Only the availability states owned by telemetry are replaced; other operator states remain.
        if (robot.getStatus() == null || Set.of("ONLINE", "OFFLINE").contains(robot.getStatus())) robot.setStatus("ONLINE");
        if (s.batteryMillivolts() != null) {
            robot.setBatteryVoltage(volts(s.batteryMillivolts()));
            var level = level(s.batteryMillivolts());
            if (level != null) robot.setBatteryLevel(level);
        }
        if (s.pose() != null) {
            robot.setLastPositionX(scale(s.pose().x())); robot.setLastPositionY(scale(s.pose().y()));
            robot.setLastOrientation(scale(s.pose().yaw()));
        }
    }

    private Telemetry row(Robot robot, Snapshot s) {
        var t = new Telemetry();
        t.setRobot(robot); t.setRecordedAt(LocalDateTime.ofInstant(s.receivedAt(), ZoneOffset.UTC));
        t.setNetworkStatus("ONLINE");
        t.setRobotStatus(s.navigation() == null ? "UNKNOWN" : s.navigation().faulted() ? "FAULTED" : s.navigation().armed() ? "NAVIGATING" : "IDLE");
        if (s.batteryMillivolts() != null) { t.setBatteryVoltage(volts(s.batteryMillivolts())); t.setBatteryLevel(level(s.batteryMillivolts())); }
        if (s.pose() != null) { t.setPositionX(scale(s.pose().x())); t.setPositionY(scale(s.pose().y())); t.setOrientation(scale(s.pose().yaw())); }
        return t;
    }

    public boolean recentlyOnline(Long robotId) { var s=latest.get(robotId);return s!=null&&online(s); }

    private Status view(Long robotId, Snapshot s, boolean online) {
        Integer mv = s.batteryMillivolts();
        return new Status(robotId, online, "MQTT", s.receivedAt(), s.sentAt(), s.pose(), mv,
                mv == null ? null : volts(mv), mv == null ? null : level(mv), s.navigation(), online ? s.plan() : null);
    }

    private Snapshot snapshot(JsonNode n, Instant received) {
        var p = n.path("pose"); var nav = n.path("navigation"); var battery = n.path("batteryMillivolts");
        return new Snapshot(n.path("bootId").asText(), n.path("sequence").asLong(), Instant.parse(n.path("sentAt").asText()), received,
                p.isNull() ? null : new Pose("map", p.path("x").asDouble(), p.path("y").asDouble(), p.path("yaw").asDouble(), p.path("ageMs").asInt()),
                battery.isNull() ? null : battery.asInt(),
                nav.isNull() ? null : new Navigation(nav.path("armed").asBoolean(), nav.path("faulted").asBoolean(), nav.path("graphReady").asBoolean()),
                plan(n.path("plan")));
    }

    private static Plan plan(JsonNode p) {
        if (p.isMissingNode()) return null;
        var points = new java.util.ArrayList<PlanPoint>(p.path("points").size());
        for (var point : p.path("points")) points.add(new PlanPoint(point.path(0).asDouble(), point.path(1).asDouble()));
        return new Plan("map", p.path("ageMs").asInt(), List.copyOf(points));
    }

    private static boolean navChanged(Navigation previous, Navigation next) {
        if (previous == next) return false;
        if (previous == null || next == null) return true;
        return previous.armed() != next.armed() || previous.faulted() != next.faulted() || previous.graphReady() != next.graphReady();
    }

    private boolean online(Snapshot s) {
        return s.receivedAt().isAfter(Instant.now().minusSeconds(settings.getTelemetryOnlineSeconds()));
    }
    private static boolean due(Map<Long, Instant> last, Long robotId, Instant now, int seconds) {
        var previous = last.get(robotId);
        return previous == null || !now.isBefore(previous.plusSeconds(seconds));
    }
    private BigDecimal level(int millivolts) {
        Integer empty = settings.getBatteryEmptyMillivolts(), full = settings.getBatteryFullMillivolts();
        if (empty == null || full == null || full <= empty) return null;
        double ratio = Math.max(0, Math.min(1, (millivolts - empty) / (double) (full - empty)));
        return BigDecimal.valueOf(ratio * 100).setScale(2, RoundingMode.HALF_UP);
    }
    private static BigDecimal volts(int millivolts) { return BigDecimal.valueOf(millivolts).movePointLeft(3).setScale(2, RoundingMode.HALF_UP); }
    private static BigDecimal scale(double value) { return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP); }

    @PreDestroy
    void close() { worker.shutdownNow(); }
}
