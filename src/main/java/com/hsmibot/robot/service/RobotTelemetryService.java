package com.hsmibot.robot.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.alert.engine.AlertEngineSettings;
import com.hsmibot.alert.engine.PoseHistoryService;
import com.hsmibot.alert.engine.PoseHistoryService.PoseSample;
import com.hsmibot.alert.engine.PoseHistoryService.ZonePosition;
import com.hsmibot.alert.engine.ZoneResolverService;
import static com.hsmibot.environment.service.EnvironmentMonitoringService.LIVE;
import static com.hsmibot.environment.service.EnvironmentMonitoringService.STALE;
import static com.hsmibot.environment.service.EnvironmentMonitoringService.UNAVAILABLE;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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
import java.util.Objects;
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
            @Schema(description="Tuổi pose khi robot gửi (ms); null nếu lấy từ database.",example="120",nullable=true) Integer ageMs,
            @Schema(description="Nguồn pose trong hệ tọa độ bản đồ.", allowableValues={"AMCL","ODOMETRY"}, nullable=true) String source) {}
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
    @Schema(name="RobotSensorReading") public record Reading(
            @Schema(description="LIVE: số đo mới. STALE: số đo quá cũ theo app.environment.stale-seconds. UNAVAILABLE: cảm biến không trả giá trị.",
                    allowableValues={"LIVE","STALE","UNAVAILABLE"},example="LIVE") String status,
            @Schema(description="Giá trị thô; null khi UNAVAILABLE. Null không bao giờ bị quy thành 0.",example="213",nullable=true) BigDecimal value,
            @Schema(description="Đơn vị thô của giá trị.",allowableValues={"ADC_COUNT","CELSIUS","PERCENT","PPM"},example="ADC_COUNT") String unit,
            @Schema(description="Metric tương ứng trong sensor_threshold.",allowableValues={"SMOKE","AIR_QUALITY","TEMPERATURE","HUMIDITY"},example="SMOKE") String metric,
            @Schema(description="Tuổi hiệu dụng (ms) = thời gian Backend giữ mẫu + ageMs robot báo; null khi UNAVAILABLE.",example="1420",nullable=true) Long ageMs) {}
    @Schema(name="RobotGasEstimate") public record GasEstimate(
            @Schema(description="PROPANE_EQ và CO2_EQ là tên mô hình ước lượng. RELATIVE_RESPONSE là phản hồi tương đối.",example="RELATIVE_RESPONSE") String gas,
            @Schema(description="Vòng đời hiệu chuẩn R0. READY (legacy) = CALIBRATED + measurement READY.",
                    allowableValues={"READY","CALIBRATED","UNCALIBRATED","WARMING_UP","INVALID","MISSING_HARDWARE_CONFIG","INVALID_ADC","OUT_OF_RANGE","BELOW_RANGE"},example="UNCALIBRATED") String calibrationStatus,
            @Schema(description="ppm ước lượng do robot tính. Null khi chưa có phép quy đổi hợp lệ.",nullable=true) BigDecimal ppm,
            @Schema(description="Điện trở cảm biến Rs (ohm) nếu Robot gửi.",nullable=true) BigDecimal rsOhm,
            @Schema(description="Tỷ lệ Rs/R0 nếu Robot gửi.",nullable=true) BigDecimal rsOverR0,
            @Schema(description="READY = trong dải; BELOW_RANGE/OUT_OF_RANGE = ngoại suy (độ tin cậy thấp). Null trên Robot cũ.",nullable=true,
                    allowableValues={"READY","BELOW_RANGE","OUT_OF_RANGE","UNAVAILABLE"}) String measurementStatus) {}
    @Schema(name="RobotEnvironment") public record Environment(
            @Schema(description="Thời điểm Backend nhận mẫu telemetry gần nhất (UTC).") Instant receivedAt,
            @Schema(description="Tuổi mẫu do robot báo lúc gửi (ms); null khi robot không có mẫu dùng được.",example="420",nullable=true) Integer sampleAgeMs,
            @Schema(description="MQ-2, ADC thô.") Reading mq2RawAdc,
            @Schema(description="MQ-135, ADC thô.") Reading mq135RawAdc,
            @Schema(description="DHT22 nhiệt độ, °C.") Reading temperatureC,
            @Schema(description="DHT22 độ ẩm, %.") Reading humidityPct,
            @Schema(description="Phản hồi tương đối MQ-2 và trạng thái hiệu chuẩn; null nếu không gửi.",nullable=true) GasEstimate mq2,
            @Schema(description="Phản hồi tương đối MQ-135 và trạng thái hiệu chuẩn; null nếu không gửi.",nullable=true) GasEstimate mq135, Reading mq2Adc, Reading mq135Adc) {
        public Environment(Instant receivedAt, Integer sampleAgeMs, Reading mq2RawAdc, Reading mq135RawAdc,
                           Reading temperatureC, Reading humidityPct, GasEstimate mq2, GasEstimate mq135) {
            this(receivedAt, sampleAgeMs, mq2RawAdc, mq135RawAdc, temperatureC, humidityPct, mq2, mq135, null, null);
        }
    }
    @Schema(name="RobotCurrentZone", description="Display zone from a recent pose on the active map.")
    public record CurrentZone(Long mapId, Long zoneId, String zoneName, Instant sampledAt) {}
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
            @Schema(description="Đường Nav2 đang đi; null khi robot không có đường mới (đứng yên, đã tới đích) hoặc offline.",nullable=true) Plan plan,
            @Schema(description="Môi trường mới nhất; null khi Backend chưa từng nhận trường environment cho robot này (telemetry cũ vẫn hợp lệ).",nullable=true) Environment environment,
            @Schema(description="Localization mới nhất; null khi telemetry gần nhất không có khóa localization (Gateway cũ, không có nguồn). Chỉ để hiển thị, không cấp quyền thực thi.",nullable=true) Localization localization,
            @Schema(description="Chế độ Robot (Mode Manager) mới nhất; null khi telemetry gần nhất không có khóa mode (Robot cũ, coi như NAVIGATION).",nullable=true) Mode mode,
            @Schema(description="Giới hạn vận tốc Teleop Gateway thực sự chấp nhận; null khi Robot cũ không gửi khóa teleop. Chỉ để hiển thị và đặt biên slider — Gateway vẫn là nơi enforce.",nullable=true) TeleopLimits teleop,
            @Schema(description="Thông số máy Pi mới nhất; null khi Robot cũ không gửi khóa host hoặc Backend chưa nhận telemetry. Chỉ để hiển thị.",nullable=true) Host host,
            @Schema(description="Confirmed zone; null outside a zone or when the pose is no longer valid.",nullable=true) CurrentZone currentZone) {}
    @Schema(name="RobotHost") public record Host(
            @Schema(description="Tuổi mẫu khi robot gửi (ms).",example="0") Integer ageMs,
            @Schema(description="Hostname của Pi; null khi không đọc được.",example="hsmibot",nullable=true) String hostname,
            @Schema(description="Model bo mạch; null khi không đọc được.",example="Raspberry Pi 5 Model B Rev 1.0",nullable=true) String model,
            @Schema(description="Serial CPU/bo mạch Pi, hex thường; khác serial đăng ký House.",example="d83add36a1b2c3d4",nullable=true) String serial,
            @Schema(description="Số nhân CPU.",example="4",nullable=true) Integer cpuCount,
            @Schema(description="Mức dùng CPU, %; null ở mẫu đầu hoặc khi không đo được.",example="18.4",nullable=true) BigDecimal cpuPercent,
            @Schema(description="Nhiệt độ CPU, °C.",example="47.2",nullable=true) BigDecimal cpuTempC,
            @Schema(description="Bộ nhớ đã dùng, %.",example="41.5",nullable=true) BigDecimal memoryPercent,
            @Schema(description="Thời gian Pi đã chạy, giây.",example="86421",nullable=true) Long uptimeSeconds) {}
    @Schema(name="RobotTeleopLimits") public record TeleopLimits(
            @Schema(description="Trần vận tốc dài opt-in (HSMIBOT_MAX_LINEAR_SPEED) Gateway đang áp dụng; 0 nghĩa là Robot từ chối Teleop.",example="0.20") double maxLinearSpeed,
            @Schema(description="Trần vận tốc góc, cố định và độc lập với profile tuyến tính.",example="0.80") double maxAngularSpeed) {}
    @Schema(name="RobotMode") public record Mode(
            @Schema(description="Chế độ đang chạy; null khi Robot có Mode Manager nhưng chưa có trạng thái (mode:null).",allowableValues={"NAVIGATION","MAPPING"},example="MAPPING",nullable=true) String mode,
            @Schema(description="SWITCHING: đang khởi động lại launch theo chế độ mới.",allowableValues={"ACTIVE","SWITCHING","FAILED"},example="ACTIVE",nullable=true) String state,
            @Schema(description="Map đang đăng ký trên Robot.",example="map_apartment_20261104",nullable=true) String activeMap,
            @Schema(description="SHA-256 (hex thường) PGM của activeMap theo registry Robot; null khi Robot cũ không gửi hoặc chưa có.",example="9f2c4e0a1b3d5f7092a4c6e8b0d2f4a6c8e0a2b4d6f8091a3c5e7f9b1d3f5a7c",nullable=true) String activeMapSha256,
            @Schema(description="Map trước lần Apply gần nhất (dùng cho rollback).",example="null",nullable=true) String previousMap,
            @Schema(description="Danh mục map trên Robot (tối đa 32).",example="[\"map_apartment_20261104\",\"home_20261110\"]") List<String> maps,
            @Schema(description="requestId OPERATION gần nhất Mode Manager đã xử lý.",example="3f0c2a8e-6b1d-4c1e-9a55-0d7f1d7f6a01",nullable=true) String lastRequestId,
            @Schema(description="Kết quả cuối: MODE_ACTIVE, MAP_SAVED, MAP_APPLIED, MAP_ROLLED_BACK, START_SAVED hoặc mã lỗi.",example="MAP_SAVED",nullable=true) String lastResult,
            @Schema(description="Cách lái khi MAPPING: AUTO = Robot tự quét frontier (Teleop tay bị khóa); MANUAL = điều khiển tay. null khi NAVIGATION hoặc Robot cũ.",allowableValues={"AUTO","MANUAL"},example="MANUAL",nullable=true) String driveMode,
            @Schema(description="Tuổi status.json khi robot gửi (ms).",example="800",nullable=true) Integer ageMs,
            @Schema(description="Còn mới: thời gian Backend giữ mẫu + ageMs không vượt cửa sổ online telemetry.",example="true") boolean live) {}
    private record ModeSample(String mode, String state, String activeMap, String activeMapSha256, String previousMap, List<String> maps,
                              String lastRequestId, String lastResult, String driveMode, int ageMs) {}
    @Schema(name="RobotLocalizationCovariance") public record Covariance(
            @Schema(description="Độ lệch chuẩn x (m).",example="0.21") double x,
            @Schema(description="Độ lệch chuẩn y (m).",example="0.18") double y,
            @Schema(description="Độ lệch chuẩn yaw (rad).",example="0.12") double yaw) {}
    @Schema(name="RobotLocalization") public record Localization(
            @Schema(description="READY chỉ khi LocalizationGuard xác nhận; null khi Robot có nguồn nhưng chưa có trạng thái mới (localization:null).",allowableValues={"READY","UNVERIFIED"},example="UNVERIFIED",nullable=true) String status,
            @Schema(description="START của map đang dùng.",allowableValues={"CONFIGURED","UNCONFIGURED","INVALID"},example="CONFIGURED",nullable=true) String startPose,
            @Schema(allowableValues={"ACTIVE","INACTIVE"},example="ACTIVE",nullable=true) String amcl,
            @Schema(description="Tuổi trạng thái khi robot gửi (ms).",example="400",nullable=true) Integer ageMs,
            @Schema(description="Độ lệch chuẩn từ /amcl_pose gần nhất; null nếu chưa có.",nullable=true) Covariance covariance,
            @Schema(description="Còn mới: thời gian Backend giữ mẫu + ageMs không vượt cửa sổ online telemetry.",example="true") boolean live) {}
    private record LocalizationSample(String status, String startPose, String amcl, int ageMs, Covariance covariance, Long missionId) {}
    /** One Arduino line as it arrived on the wire: every sensor shares ageMs, a null value is that sensor reporting nothing. */
    private record Sample(int ageMs, Integer mq2RawAdc, Integer mq135RawAdc, BigDecimal temperatureC, BigDecimal humidityPct,
                          GasEstimate mq2, GasEstimate mq135, boolean filteredMq, Integer mq2Adc, Integer mq135Adc) {}
    /**
     * {@code environmentReported} is the wire distinction the contract makes: the key was present,
     * whether as an object or as an explicit null. A null {@code environment} with the flag set is a
     * robot that has an environment source but no usable sample, which is UNAVAILABLE; the flag
     * clear is a robot with no environment source at all, which reports nothing.
     */
    private record Snapshot(String bootId, long sequence, Instant sentAt, Instant receivedAt, Pose pose,
                            Integer batteryMillivolts, Navigation navigation, Plan plan,
                            boolean environmentReported, Sample environment,
                            boolean localizationReported, LocalizationSample localization,
                            boolean modeReported, ModeSample mode, TeleopLimits teleop, Host host) {}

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
    private final com.hsmibot.environment.EnvironmentSettings environment;
    private final com.hsmibot.environment.service.EnvironmentMonitoringService monitoring;
    private final com.hsmibot.environment.service.MqAdcMonitoring mqAdc;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final PoseHistoryService poseHistory;
    private final ZoneResolverService zoneResolver;
    private final AlertEngineSettings locationSettings;
    private record ZoneReading(long epoch, ZonePosition position) {}
    private final Map<Long, ZoneReading> zonePositions = new ConcurrentHashMap<>();
    private final Map<Long, Long> locationEpochs = new ConcurrentHashMap<>();
    private final Map<Long, Long> processedLocationEpochs = new java.util.HashMap<>();
    /** Published from the telemetry worker (never the MQTT callback thread) for every accepted sample with a non-null mode. */
    public record ModeObserved(Long robotId, Mode mode) {}
    /** Robots whose telemetry has carried the optional environment field at least once. */
    private final Set<Long> environmentSeen = ConcurrentHashMap.newKeySet();
    /** The per-sensor LIVE/STALE/UNAVAILABLE tuple last pushed, so a sweep only pushes real transitions. */
    private final Map<Long, String> environmentState = new ConcurrentHashMap<>();
    private volatile boolean reconciled;
    private volatile boolean sweepScheduledEnabled = true;
    private volatile long nextRejectLog;
    // Database work stays off the MQTT callback thread; bounded so a slow DB drops old samples.
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(16), r -> { var t = new Thread(r, "robot-telemetry"); t.setDaemon(true); return t; },
            new ThreadPoolExecutor.DiscardOldestPolicy());

    public RobotTelemetryService(MqttSettings settings, MqttContract contract, RobotRepository robots,
            TelemetryRepository history, HouseAccess access, PlatformTransactionManager tm,
            com.hsmibot.realtime.HouseRealtimePublisher realtime,
            com.hsmibot.environment.EnvironmentSettings environment,
            com.hsmibot.environment.service.EnvironmentMonitoringService monitoring,
            com.hsmibot.environment.service.MqAdcMonitoring mqAdc,
            org.springframework.context.ApplicationEventPublisher events,
            PoseHistoryService poseHistory,
            @org.springframework.context.annotation.Lazy ZoneResolverService zoneResolver,
            AlertEngineSettings locationSettings) {
        this.settings=settings; this.contract=contract; this.robots=robots; this.history=history; this.access=access; this.tx=new TransactionTemplate(tm);
        this.realtime=realtime; this.environment=environment; this.monitoring=monitoring; this.mqAdc=mqAdc; this.events=events;
        this.poseHistory = poseHistory;
        this.zoneResolver = zoneResolver;
        this.locationSettings = locationSettings;
        environment.validate();
    }

    @Autowired(required = false)
    void setSweepScheduledEnabled(@Value("${app.robot.mqtt.telemetry-sweep-enabled:true}") boolean sweepScheduledEnabled) {
        this.sweepScheduledEnabled = sweepScheduledEnabled;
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
        // The key being present at all is what proves the robot has an environment source, so a
        // robot that only ever publishes environment:null still reports UNAVAILABLE, not "no source".
        if (snapshot.environmentReported()) environmentSeen.add(robotId);
        boolean resetLocation = !localizationReady(snapshot)
                || (prior != null && (!localizationReady(prior) || !sameLocationSource(prior, snapshot)));
        long locationEpoch = resetLocation ? locationEpochs.merge(robotId, 1L, Long::sum)
                : locationEpochs.getOrDefault(robotId, 0L);
        Instant boundary = snapshot.sentAt().isBefore(snapshot.receivedAt())
                ? snapshot.sentAt() : snapshot.receivedAt();
        if (resetLocation) {
            poseHistory.invalidate(robotId, boundary);
            zoneResolver.invalidateHistory(robotId, boundary);
            zonePositions.remove(robotId);
        }
        // Alert location reads this in-memory history even when the I/O worker is backlogged.
        var candidate = locationPose(snapshot);
        var pose = resetLocation && candidate != null && candidate.at().isBefore(boundary) ? null : candidate;
        if (pose != null) poseHistory.record(robotId, pose);
        latest.put(robotId, snapshot);
        worker.execute(() -> {
            record(robotId, snapshot);
            if (snapshot.mode() != null) observed(robotId, snapshot);
            Long houseId = houses.get(robotId);
            if (houseId == null) return;
            trackZone(robotId, houseId, snapshot, pose, locationEpoch);
            Status view = view(robotId, snapshot, true);
            realtime.robot(houseId, view, "robot.telemetry.updated");
            var previousMission = preparingMission(prior);
            var currentMission = preparingMission(snapshot);
            if (!Objects.equals(previousMission, currentMission)) {
                if (previousMission != null) realtime.missionPreparation(houseId, robotId, previousMission, false);
                if (currentMission != null) realtime.missionPreparation(houseId, robotId, currentMission, true);
            }
            if (snapshot.pose() != null) realtime.robot(houseId, view, "robot.position.updated");
            boolean statusChanged = prior == null
                    || navChanged(prior.navigation(), snapshot.navigation())
                    || !Objects.equals(prior.mode(), snapshot.mode());
            if (statusChanged) realtime.robot(houseId, view, "robot.status.changed");
            // Environment is a separate concern from Mission and navigation: it is judged on the
            // worker thread and never blocks or alters ACK, StepResult or command dispatch.
            if (view.environment() != null) {
                environmentState.put(robotId, tuple(view.environment()));
                realtime.robot(houseId, view, "robot.environment.updated");
                monitor(robotId, view, snapshot, true);
            }
        });
    }

    /** A dropped event is harmless: the Robot repeats the same mode every sample and listeners are idempotent. */
    private void observed(Long robotId, Snapshot snapshot) {
        try {
            events.publishEvent(new ModeObserved(robotId, mode(snapshot)));
        } catch (RuntimeException e) {
            log.warn("Robot mode observation deferred ({})", e.getClass().getSimpleName());
        }
    }

    /**
     * Re-pushes and re-judges environment state without new telemetry, so a sensor that stops
     * reporting becomes STALE on the Backend clock instead of waiting for an MQTT callback.
     */
    private void environmentSweep(Long robotId) {
        if (!environmentSeen.contains(robotId)) return;
        var s = latest.get(robotId);
        Long houseId = houses.get(robotId);
        if (s == null || houseId == null) return;
        Status view = view(robotId, s, online(s));
        if (view.environment() == null) return;
        String tuple = tuple(view.environment());
        boolean changed = !tuple.equals(environmentState.get(robotId));
        if (changed) {
            environmentState.put(robotId, tuple);
            realtime.robot(houseId, view, "robot.environment.updated");
        }
        monitor(robotId, view, s, false);
    }

    private void monitor(Long robotId, Status view, Snapshot snapshot, boolean newPacket) {
        Environment sample = view.environment();
        Instant now = Instant.now();
        Instant sampledAt = sample.sampleAgeMs() == null ? null : snapshot.sentAt().minusMillis(sample.sampleAgeMs());
        boolean fresh = sampledAt != null && !sampledAt.isBefore(now.minusSeconds(environment.getStaleSeconds()))
                && !sampledAt.isAfter(now.plusSeconds(environment.getStaleSeconds()));
        var wire = snapshot.environment();
        if (newPacket && fresh && view.online() && wire != null && wire.filteredMq()) {
            try {
                mqAdc.accept(robotId, sampledAt, wire.mq2Adc(), wire.mq135Adc());
            } catch (RuntimeException e) {
                log.warn("MQ ADC monitoring deferred ({})", e.getClass().getSimpleName());
            }
        }
        try {
            monitoring.evaluate(robotId,
                    environmentReadings(sample, view.online(), fresh ? sampledAt : null, newPacket && fresh), now);
        } catch (RuntimeException e) {
            log.warn("Environment monitoring deferred ({})", e.getClass().getSimpleName());
        }
    }

    static List<com.hsmibot.environment.service.EnvironmentMonitoringService.Reading> environmentReadings(
            Environment view, boolean online, Instant sampledAt, boolean ppmFresh) {
        var mq2 = rawGasReading("SMOKE", view.mq2RawAdc(), online, sampledAt);
        var mq135 = rawGasReading("AIR_QUALITY", view.mq135RawAdc(), online, sampledAt);
        return List.of(mq2, mq135, reading(view.temperatureC(), sampledAt), reading(view.humidityPct(), sampledAt),
                ppmReading("LPG_PPM", "PROPANE_EQ", mq2, view.mq2(), ppmFresh),
                ppmReading("AIR_QUALITY_PPM", "CO2_EQ", mq135, view.mq135(), ppmFresh));
    }

    private static com.hsmibot.environment.service.EnvironmentMonitoringService.Reading rawGasReading(
            String metric, Reading raw, boolean online, Instant sampledAt) {
        String status = !online && LIVE.equals(raw.status()) ? STALE : raw.status();
        if (LIVE.equals(status) && (raw.value().signum() <= 0
                || raw.value().compareTo(BigDecimal.valueOf(1023)) >= 0)) {
            status = com.hsmibot.environment.service.EnvironmentMonitoringService.SATURATED;
        }
        return new com.hsmibot.environment.service.EnvironmentMonitoringService.Reading(
                metric, status, raw.value(), sampledAt);
    }

    private static com.hsmibot.environment.service.EnvironmentMonitoringService.Reading ppmReading(
            String metric, String model, com.hsmibot.environment.service.EnvironmentMonitoringService.Reading raw,
            GasEstimate estimate, boolean ppmFresh) {
        boolean verified = ppmFresh && raw.live() && estimate != null && model.equals(estimate.gas())
                && "CALIBRATED".equals(estimate.calibrationStatus()) && "READY".equals(estimate.measurementStatus())
                && estimate.ppm() != null && estimate.rsOverR0() != null
                && estimate.ppm().signum() > 0
                && (!"PROPANE_EQ".equals(model) || (estimate.ppm().compareTo(BigDecimal.valueOf(300)) >= 0
                && estimate.ppm().compareTo(BigDecimal.valueOf(10000)) <= 0));
        String status = verified ? LIVE : (STALE.equals(raw.status()) ? STALE : UNAVAILABLE);
        return new com.hsmibot.environment.service.EnvironmentMonitoringService.Reading(
                metric, status, verified ? estimate.ppm() : null, ppmFresh ? raw.sampledAt() : null);
    }
    private static com.hsmibot.environment.service.EnvironmentMonitoringService.Reading reading(Reading r, Instant sampledAt) {
        return new com.hsmibot.environment.service.EnvironmentMonitoringService.Reading(r.metric(), r.status(), r.value(), sampledAt);
    }
    private static String tuple(Environment e) {
        return e.mq2RawAdc().status() + "/" + e.mq135RawAdc().status() + "/"
                + e.temperatureC().status() + "/" + e.humidityPct().status() + "/"
                + gasTuple(e.mq2()) + "/" + gasTuple(e.mq135());
    }
    private static String gasTuple(GasEstimate g) {
        if (g == null) return "-";
        return g.gas() + ":" + g.calibrationStatus() + ":" + g.measurementStatus()
                + ":" + (g.ppm() == null ? "-" : g.ppm().toPlainString());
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
                        robot.getLastOrientation() == null ? 0 : robot.getLastOrientation().doubleValue(), null, null);
        Instant seen = robot.getLastSeenAt() == null ? null : robot.getLastSeenAt().atZone(ZoneOffset.UTC).toInstant();
        // Environment is in-memory latest state only; a database view never claims a sensor reading.
        return new Status(robot.getRobotId(), false, "DATABASE", seen, null, pose, null, robot.getBatteryVoltage(),
                robot.getBatteryLevel(), null, null, null, null, null, null, null, null);
    }

    @Scheduled(fixedDelayString="${app.robot.mqtt.telemetry-sweep-ms:1000}")
    void sweepScheduled() {
        if (sweepScheduledEnabled) sweep();
    }

    public void sweep() {
        // A tick that races application shutdown must not reject work onto the scheduler thread.
        if (!settings.isEnabled() || settings.getRobotDatabaseId() == null || worker.isShutdown()) return;
        var cutoff = Instant.now().minusSeconds(settings.getTelemetryOnlineSeconds());
        if (!reconciled) {
            // A row left ONLINE by a previous Backend process must not look alive without telemetry.
            reconciled = true;
            Long robotId = settings.getRobotDatabaseId();
            worker.execute(() -> markOffline(robotId, cutoff));
        }
        for (var e : latest.entrySet())
            if (e.getValue().receivedAt().isBefore(cutoff) && offline.add(e.getKey())) worker.execute(() -> markOffline(e.getKey(), cutoff));
        for (Long robotId : latest.keySet()) worker.execute(() -> {
            var position = recentZonePosition(robotId);
            if (position == null && zonePositions.remove(robotId) != null) {
                zoneResolver.resetTracking(robotId);
                var snapshot = latest.get(robotId);
                var houseId = houses.get(robotId);
                if (snapshot != null && houseId != null)
                    realtime.robot(houseId, view(robotId, snapshot, online(snapshot)), "robot.position.updated");
            }
            environmentSweep(robotId);
        });
    }

    private boolean localizationReady(Snapshot snapshot) {
        return snapshot.localization() != null && "READY".equalsIgnoreCase(snapshot.localization().status())
                && "ACTIVE".equals(snapshot.localization().amcl())
                && snapshot.localization().ageMs() <= locationSettings.getPoseMaxAge().toMillis()
                && (!snapshot.modeReported() || snapshot.mode() != null
                && "NAVIGATION".equals(snapshot.mode().mode()) && "ACTIVE".equals(snapshot.mode().state())
                && snapshot.mode().ageMs() <= settings.getTelemetryOnlineSeconds() * 1000L);
    }

    private static boolean sameLocationSource(Snapshot first, Snapshot second) {
        return first.bootId().equals(second.bootId())
                && Objects.equals(first.mode() == null ? null : first.mode().activeMap(),
                                  second.mode() == null ? null : second.mode().activeMap())
                && Objects.equals(first.mode() == null ? null : first.mode().activeMapSha256(),
                                  second.mode() == null ? null : second.mode().activeMapSha256());
    }

    private PoseSample locationPose(Snapshot s) {
        if (s.pose() == null || !"map".equals(s.pose().frameId()) || !localizationReady(s)
                || s.sentAt().isAfter(s.receivedAt().plus(locationSettings.getMaxPoseInterpolationGap()))) return null;
        Instant at = s.sentAt().minusMillis(s.pose().ageMs());
        if (at.isAfter(s.receivedAt())) at = s.receivedAt();
        if (!freshLocation(at)) return null;
        var mode = s.mode();
        return new PoseSample(at, null, mode == null ? null : mode.activeMap(),
                s.pose().x(), s.pose().y(), s.pose().yaw(), true,
                mode == null ? null : mode.activeMapSha256(), s.pose().source());
    }

    private boolean freshLocation(Instant at) {
        return !at.isBefore(Instant.now().minus(locationSettings.getPoseMaxAge()));
    }

    private void trackZone(Long robotId, Long houseId, Snapshot snapshot, PoseSample pose, long epoch) {
        if (epoch != locationEpochs.getOrDefault(robotId, 0L)) return;
        if (!Objects.equals(processedLocationEpochs.put(robotId, epoch), epoch)) zoneResolver.resetTracking(robotId);
        if (!localizationReady(snapshot)) return;
        if (pose != null && freshLocation(pose.at())) {
            try {
                var position = zoneResolver.track(robotId, houseId, pose);
                if (epoch != locationEpochs.getOrDefault(robotId, 0L)) return;
                if (position == null) {
                    zonePositions.remove(robotId);
                } else {
                    zonePositions.put(robotId, new ZoneReading(epoch, position));
                }
            } catch (RuntimeException e) {
                log.warn("Robot zone resolution deferred ({})", e.getClass().getSimpleName());
            }
        }
    }

    private ZonePosition recentZonePosition(Long robotId) {
        var reading = zonePositions.get(robotId);
        return reading != null && reading.epoch() == locationEpochs.getOrDefault(robotId, 0L)
                && freshLocation(reading.position().at()) ? reading.position() : null;
    }

    private CurrentZone currentZone(Long robotId, Snapshot snapshot, boolean online) {
        if (!online || !localizationReady(snapshot)) return null;
        var position = recentZonePosition(robotId);
        return position == null || position.zoneId() == null ? null
                : new CurrentZone(position.mapId(), position.zoneId(), position.zoneName(), position.at());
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
                robot.setCurrentZoneId(null);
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
        robot.setCurrentZoneId(null); // Legacy field. The live zone is kept in memory.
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
    public boolean navigationFaulted(Long robotId) {
        var snapshot = latest.get(robotId);
        return snapshot != null && online(snapshot) && snapshot.navigation() != null && snapshot.navigation().faulted();
    }

    private static Long preparingMission(Snapshot snapshot) {
        return snapshot == null || snapshot.localization() == null ? null : snapshot.localization().missionId();
    }

    public Long localizingMissionId(Long robotId) {
        var snapshot = latest.get(robotId);
        var mission = preparingMission(snapshot);
        if (mission == null) return null;
        long elapsed = Math.max(0, java.time.Duration.between(snapshot.receivedAt(), Instant.now()).toMillis());
        return elapsed + snapshot.localization().ageMs() <= 3000 ? mission : null;
    }

    public boolean localizingMission(Long robotId, Long missionId) {
        return missionId != null && missionId.equals(localizingMissionId(robotId));
    }

    /** In-memory status for callers that already checked House access; null without telemetry or while offline. */
    public Status liveStatus(Long robotId) {
        var s = robotId == null ? null : latest.get(robotId);
        return s == null || !online(s) ? null : view(robotId, s, true);
    }

    private Status view(Long robotId, Snapshot s, boolean online) {
        Integer mv = s.batteryMillivolts();
        return new Status(robotId, online, "MQTT", s.receivedAt(), s.sentAt(), s.pose(), mv,
                mv == null ? null : volts(mv), mv == null ? null : level(mv), s.navigation(), online ? s.plan() : null,
                environment(robotId, s), localization(s), mode(s), s.teleop(), online ? s.host() : null, currentZone(robotId, s, online));
    }

    /** The latest mode only while it is fresh; null for an older Robot, no sample or stale telemetry. */
    public Mode liveMode(Long robotId) {
        var m = latestMode(robotId);
        return m != null && m.live() ? m : null;
    }
    /** The latest mode view whatever its freshness ({@code live} tells); null for an older Robot or no telemetry. */
    public Mode latestMode(Long robotId) {
        var s = robotId == null ? null : latest.get(robotId);
        return s == null ? null : mode(s);
    }

    private Mode mode(Snapshot s) {
        if (!s.modeReported()) return null;
        var m = s.mode();
        if (m == null) return new Mode(null, null, null, null, null, List.of(), null, null, null, null, false);
        long held = Math.max(0, java.time.Duration.between(s.receivedAt(), Instant.now()).toMillis());
        boolean live = held + m.ageMs() <= settings.getTelemetryOnlineSeconds() * 1000L;
        return new Mode(m.mode(), m.state(), m.activeMap(), m.activeMapSha256(), m.previousMap(), m.maps(), m.lastRequestId(), m.lastResult(), m.driveMode(), m.ageMs(), live);
    }

    /** Freshness uses the Backend receive time plus the robot-reported age, never the robot clock alone. */
    private Localization localization(Snapshot s) {
        if (!s.localizationReported()) return null;
        var l = s.localization();
        if (l == null) return new Localization(null, null, null, null, null, false);
        long held = Math.max(0, java.time.Duration.between(s.receivedAt(), Instant.now()).toMillis());
        boolean live = held + l.ageMs() <= settings.getTelemetryOnlineSeconds() * 1000L;
        return new Localization(l.status(), l.startPose(), l.amcl(), l.ageMs(), l.covariance(), live);
    }

    /**
     * Freshness never trusts the robot clock alone: the effective age is how long the Backend has
     * held the sample plus the age the robot reported for it. A missing or null environment field
     * leaves older telemetry entirely valid; it only makes every sensor UNAVAILABLE.
     */
    private Environment environment(Long robotId, Snapshot s) {
        if (!environmentSeen.contains(robotId)) return null;
        var sample = s.environment();
        long held = Math.max(0, java.time.Duration.between(s.receivedAt(), Instant.now()).toMillis());
        Long age = sample == null ? null : held + sample.ageMs();
        boolean stale = age != null && age > environment.getStaleSeconds() * 1000L;
        String status = sample == null ? UNAVAILABLE
                : stale ? STALE : LIVE;
        return new Environment(s.receivedAt(), sample == null ? null : sample.ageMs(),
                reading(status, "SMOKE", "ADC_COUNT", sample == null ? null : decimal(sample.mq2RawAdc()), age),
                reading(status, "AIR_QUALITY", "ADC_COUNT", sample == null ? null : decimal(sample.mq135RawAdc()), age),
                reading(status, "TEMPERATURE", "CELSIUS", sample == null ? null : sample.temperatureC(), age),
                reading(status, "HUMIDITY", "PERCENT", sample == null ? null : sample.humidityPct(), age),
                sample == null ? null : sample.mq2(),
                sample == null ? null : sample.mq135(),
                reading(status, "MQ2", "ADC", sample == null ? null : decimal(sample.mq2Adc()), age),
                reading(status, "MQ135", "ADC", sample == null ? null : decimal(sample.mq135Adc()), age));
    }
    /** A sensor that reported nothing is UNAVAILABLE on its own, whatever the sample's freshness is. */
    private static Reading reading(String sampleStatus, String metric, String unit, BigDecimal value, Long ageMs) {
        return value == null
                ? new Reading(UNAVAILABLE, null, unit, metric, null)
                : new Reading(sampleStatus, value, unit, metric, ageMs);
    }
    private static BigDecimal decimal(Integer value) { return value == null ? null : BigDecimal.valueOf(value); }

    private Snapshot snapshot(JsonNode n, Instant received) {
        var p = n.path("pose"); var nav = n.path("navigation"); var battery = n.path("batteryMillivolts");
        return new Snapshot(n.path("bootId").asText(), n.path("sequence").asLong(), Instant.parse(n.path("sentAt").asText()), received,
                p.isNull() ? null : new Pose("map", p.path("x").asDouble(), p.path("y").asDouble(), p.path("yaw").asDouble(),
                        p.path("ageMs").asInt(), text(p.path("source"))),
                battery.isNull() ? null : battery.asInt(),
                nav.isNull() ? null : new Navigation(nav.path("armed").asBoolean(), nav.path("faulted").asBoolean(), nav.path("graphReady").asBoolean()),
                plan(n.path("plan")), n.has("environment"), sample(n.path("environment")),
                n.has("localization"), localizationSample(n.path("localization")),
                n.has("mode"), modeSample(n.path("mode")), teleopLimits(n.path("teleop")), host(n.path("host")));
    }

    /** Absent key is an older Robot that never reported Pi host facts. */
    private static Host host(JsonNode h) {
        if (h.isMissingNode() || h.isNull() || !h.isObject()) return null;
        return new Host(h.path("ageMs").asInt(), text(h.path("hostname")), text(h.path("model")), text(h.path("serial")),
                h.path("cpuCount").isNull() ? null : h.path("cpuCount").asInt(),
                h.path("cpuPercent").isNull() ? null : h.path("cpuPercent").decimalValue(),
                h.path("cpuTempC").isNull() ? null : h.path("cpuTempC").decimalValue(),
                h.path("memoryPercent").isNull() ? null : h.path("memoryPercent").decimalValue(),
                h.path("uptimeSeconds").isNull() ? null : h.path("uptimeSeconds").asLong());
    }

    /** Absent key is an older Robot that never reported its ceilings; the Web App then keeps its own default. */
    private static TeleopLimits teleopLimits(JsonNode t) {
        if (t.isMissingNode() || t.isNull()) return null;
        return new TeleopLimits(t.path("maxLinearSpeed").asDouble(), t.path("maxAngularSpeed").asDouble());
    }

    private static ModeSample modeSample(JsonNode m) {
        if (m.isMissingNode() || m.isNull()) return null;
        var maps = new java.util.ArrayList<String>(m.path("maps").size());
        for (var map : m.path("maps")) maps.add(map.asText());
        return new ModeSample(m.path("mode").asText(), m.path("state").asText(), text(m.path("activeMap")), text(m.path("activeMapSha256")), text(m.path("previousMap")),
                List.copyOf(maps), text(m.path("lastRequestId")), text(m.path("lastResult")), text(m.path("driveMode")), m.path("ageMs").asInt());
    }
    private static String text(JsonNode v) { return v.isNull() || v.isMissingNode() ? null : v.asText(); }

    private static LocalizationSample localizationSample(JsonNode l) {
        if (l.isMissingNode() || l.isNull()) return null;
        var c = l.path("covariance");
        return new LocalizationSample(l.path("status").asText(), l.path("startPose").asText(), l.path("amcl").asText(), l.path("ageMs").asInt(),
                c.isNull() ? null : new Covariance(c.path("x").asDouble(), c.path("y").asDouble(), c.path("yaw").asDouble()),
                l.has("missionId") ? l.path("missionId").asLong() : null);
    }

    private static Sample sample(JsonNode e) {
        if (e.isMissingNode() || e.isNull()) return null;
        return new Sample(e.path("ageMs").asInt(),
                e.path("mq2RawAdc").isNull() ? null : e.path("mq2RawAdc").asInt(),
                e.path("mq135RawAdc").isNull() ? null : e.path("mq135RawAdc").asInt(),
                e.path("temperatureC").isNull() ? null : e.path("temperatureC").decimalValue(),
                e.path("humidityPct").isNull() ? null : e.path("humidityPct").decimalValue(),
                e.has("mq2Adc") ? null : gasEstimate(e.path("mq2")),
                e.has("mq135Adc") ? null : gasEstimate(e.path("mq135")), e.has("mq2Adc"),
                e.path("mq2Adc").isIntegralNumber() ? e.path("mq2Adc").asInt() : null,
                e.path("mq135Adc").isIntegralNumber() ? e.path("mq135Adc").asInt() : null);
    }
    private static GasEstimate gasEstimate(JsonNode n) {
        if (n.isMissingNode() || n.isNull()) return null;
        return new GasEstimate(
                n.path("gas").asText(),
                n.path("calibrationStatus").asText(),
                n.path("ppm").isNull() ? null : n.path("ppm").decimalValue(),
                n.has("rsOhm") ? n.path("rsOhm").decimalValue() : null,
                n.has("rsOverR0") ? n.path("rsOverR0").decimalValue() : null,
                n.has("measurementStatus") && !n.path("measurementStatus").isNull()
                        ? n.path("measurementStatus").asText() : null);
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
