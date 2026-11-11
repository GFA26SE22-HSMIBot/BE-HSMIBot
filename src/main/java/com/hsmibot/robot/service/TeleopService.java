package com.hsmibot.robot.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.realtime.HouseRealtimePublisher;
import com.hsmibot.robot.api.TeleopRequest;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.workflow.mqtt.MqttSettings;
import com.hsmibot.workflow.mqtt.MqttWire;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

@Service
public class TeleopService {
    private static final Logger log = LoggerFactory.getLogger(TeleopService.class);
    /** Message header the STOMP interceptor stamps on arrival, before the inbound executor queue. */
    public static final String INGRESS_HEADER = "hsmibot.teleopIngressNanos";
    /** Every Web page load opens a new session id, so both session maps must stay bounded. */
    private static final int MAX_SESSIONS = 256;
    private static final Duration SESSION_RETENTION = Duration.ofMinutes(5);
    /** Mission states in which the Robot already holds, or may still hold, motion authority. */
    private static final List<String> MOTION_OWNED = List.of("RUNNING", "CANCEL_REQUESTED", "RECONCILING");
    /** Same validity the wire carries (expiresAt - sentAt), counted from Backend ingress. */
    static final long FRAME_TTL_NANOS = Duration.ofMillis(350).toNanos();
    /** Membership, Robot and Mission-ownership answers are reused at most this long. */
    static final long ADMISSION_TTL_NANOS = Duration.ofSeconds(30).toNanos();
    /**
     * After a Mission start the fence holds at least this long even when the database still shows no
     * motion-owning Mission, because the starting transaction may not have committed yet.
     */
    static final long MISSION_FENCE_SETTLE_NANOS = Duration.ofSeconds(2).toNanos();
    /** Ingress-to-publish samples, reported as p50/p95 instead of one line per velocity frame. */
    private static final int LATENCY_WINDOW = 64;
    private final HouseAccess access;
    private final RobotRepository robots;
    private final MissionRepository missions;
    private final MqttSettings mqttSettings;
    private final ObjectProvider<MqttWire> mqttWires;
    private final ObjectProvider<HouseRealtimePublisher> realtimePublishers;
    private final LongSupplier nanos;
    private final JsonMapper json = JsonMapper.builder().build();

    private final ConcurrentHashMap<Long, Control> controls = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Session> sessionHouses = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, TeleopStatus> acknowledgements = new ConcurrentHashMap<>();
    /** Highest sequence seen per session, kept across STOP so a late movement frame can never follow it. */
    private final ConcurrentHashMap<String, Long> highWater = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Admission> admissions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Long> missionFences = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Object> robotLocks = new ConcurrentHashMap<>();
    private final Object admissionRefresh = new Object();
    private final AtomicLong staleDrops = new AtomicLong();
    private final long[] latencyNanos = new long[LATENCY_WINDOW];
    private int latencySamples;

    public TeleopService(HouseAccess access, RobotRepository robots, MissionRepository missions,
                         MqttSettings mqttSettings, ObjectProvider<MqttWire> mqttWires) {
        this(access, robots, missions, mqttSettings, mqttWires, null, System::nanoTime);
    }

    @Autowired
    public TeleopService(HouseAccess access, RobotRepository robots, MissionRepository missions,
                         MqttSettings mqttSettings, ObjectProvider<MqttWire> mqttWires,
                         ObjectProvider<HouseRealtimePublisher> realtimePublishers) {
        this(access, robots, missions, mqttSettings, mqttWires, realtimePublishers, System::nanoTime);
    }

    TeleopService(HouseAccess access, RobotRepository robots, MissionRepository missions,
                  MqttSettings mqttSettings, ObjectProvider<MqttWire> mqttWires,
                  ObjectProvider<HouseRealtimePublisher> realtimePublishers, LongSupplier nanos) {
        this.access = access;
        this.robots = robots;
        this.missions = missions;
        this.mqttSettings = mqttSettings;
        this.mqttWires = mqttWires;
        this.realtimePublishers = realtimePublishers;
        this.nanos = nanos;
    }

    public Dispatch dispatchTeleop(Long accountId, Long houseId, TeleopRequest req) {
        return dispatchTeleop(accountId, houseId, req, nanos.getAsLong());
    }

    /**
     * Deliberately not {@code @Transactional}: a held key sends a frame every 100 ms. The database is
     * consulted only when the cached admission is missing or older than {@link #ADMISSION_TTL_NANOS};
     * every frame is aged from {@code ingressNanos}, the moment the Backend received it, and a movement
     * frame older than {@link #FRAME_TTL_NANOS} is dropped instead of being published late.
     */
    public Dispatch dispatchTeleop(Long accountId, Long houseId, TeleopRequest req, long ingressNanos) {
        double lx = req.linearX();
        double az = req.angularZ();
        if (!Double.isFinite(lx) || !Double.isFinite(az) || Math.abs(lx) > 0.5001 || Math.abs(az) > 0.5001) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VELOCITY_LIMIT_EXCEEDED",
                    "Vận tốc vượt quá hard ceiling (|linear.x| <= 0.50 m/s, |angular.z| <= 0.50 rad/s).");
        }
        boolean stop = lx == 0.0 && az == 0.0;
        // A queued backlog is discarded here, before it can cost a database round trip.
        if (!stop && stale(ingressNanos)) throw staleFrame();

        Long robotId = stop ? stopTarget(accountId, houseId, req) : admitMovement(accountId, houseId, req);

        var wire = mqttWires.getIfAvailable();
        if (wire == null || !wire.ready()) {
            if (!stop) controls.remove(robotId);
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TELEOP_UNAVAILABLE",
                    "Kênh MQTT tới Robot chưa sẵn sàng.");
        }

        // Fencing and publication are one step per Robot, so a STOP and a movement frame handled on
        // different threads reach MQTT in the order they were admitted, never inverted.
        boolean published;
        synchronized (robotLocks.computeIfAbsent(robotId, id -> new Object())) {
            long last = highWater.getOrDefault(req.sessionId(), -1L);
            if (!stop) {
                if (req.sequence() <= last) {
                    throw new ApiException(HttpStatus.CONFLICT, "TELEOP_SEQUENCE_REPLAY",
                            "Lệnh Teleop cũ hoặc trùng đã bị từ chối.");
                }
                if (missionFences.containsKey(robotId)) throw robotBusy();
                var old = controls.get(robotId);
                if (old != null && old.deadline().isAfter(Instant.now()) &&
                        (!old.accountId().equals(accountId) || !old.sessionId().equals(req.sessionId()))) {
                    throw new ApiException(HttpStatus.CONFLICT, "TELEOP_SESSION_BUSY",
                            "Robot đang được điều khiển bởi một phiên Teleop khác.");
                }
                if (stale(ingressNanos)) throw staleFrame();
            }
            highWater.merge(req.sessionId(), req.sequence(), Math::max);
            if (stop) controls.remove(robotId);
            else controls.put(robotId, new Control(accountId, houseId, req.sessionId(), req.sequence(),
                    Instant.now().plusMillis(350)));
            // A late STOP still releases the Backend state above; the Gateway would only reject it as
            // expired, and its own 350 ms lease already stops the Robot without it.
            published = !stale(ingressNanos);
            if (published) {
                try {
                    wire.publish(mqttSettings.teleop(), payload(req, lx, az, ingressNanos), 1);
                } catch (RuntimeException error) {
                    if (!stop) controls.remove(robotId);
                    log.warn("Teleop MQTT publication failed");
                    throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TELEOP_UNAVAILABLE",
                            "Không thể chuyển lệnh Teleop tới Robot.");
                }
            }
        }
        var now = Instant.now();
        sessionHouses.put(req.sessionId(), new Session(houseId, now));
        retainRecentSessions(now);
        if (published) sampleLatency(nanos.getAsLong() - ingressNanos);
        return new Dispatch(robotId);
    }

    /** A Mission is about to own motion on this Robot: refuse Teleop until the database shows it gone. */
    public void missionStarting(Long robotId) {
        if (robotId == null) return;
        missionFences.put(robotId, nanos.getAsLong());
        controls.remove(robotId);
        admissions.values().removeIf(admission -> robotId.equals(admission.robotId()));
    }

    /** True while a non-stop Teleop command still holds its short control window for this Robot. */
    public boolean controlActive(Long robotId) {
        var control = robotId == null ? null : controls.get(robotId);
        return control != null && control.deadline().isAfter(Instant.now());
    }

    private boolean stale(long ingressNanos) {
        return nanos.getAsLong() - ingressNanos > FRAME_TTL_NANOS;
    }

    private ApiException staleFrame() {
        long dropped = staleDrops.incrementAndGet();
        if (dropped == 1 || dropped % 50 == 0) log.info("TELEOP_FRAME_STALE dropped={}", dropped);
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TELEOP_FRAME_STALE",
                "Lệnh Teleop tới Backend quá 350 ms nên đã bị bỏ; hãy nhấn lại.");
    }

    private static ApiException robotBusy() {
        return new ApiException(HttpStatus.CONFLICT, "ROBOT_BUSY",
                "Robot đang chạy Mission; Teleop không được tranh quyền Navigation.");
    }

    /** The session that holds the control releases it without a database round trip. */
    private Long stopTarget(Long accountId, Long houseId, TeleopRequest req) {
        for (var entry : controls.entrySet()) {
            var control = entry.getValue();
            if (control.sessionId().equals(req.sessionId()) && control.accountId().equals(accountId) &&
                    control.houseId().equals(houseId) &&
                    (req.robotId() == null || req.robotId().equals(entry.getKey()))) {
                return entry.getKey();
            }
        }
        return admit(accountId, houseId, req, false);
    }

    private Long admitMovement(Long accountId, Long houseId, TeleopRequest req) {
        Long robotId = admit(accountId, houseId, req, true);
        Long fencedAt = missionFences.get(robotId);
        if (fencedAt == null) return robotId;
        // While fenced every frame asks the database; nothing is cached until the fence lifts.
        if (motionOwned(robotId) || nanos.getAsLong() - fencedAt < MISSION_FENCE_SETTLE_NANOS) throw robotBusy();
        missionFences.remove(robotId, fencedAt);
        return robotId;
    }

    /** Cached membership + Robot (+ Mission ownership for movement); a failure is never cached. */
    private Long admit(Long accountId, Long houseId, TeleopRequest req, boolean movement) {
        String key = accountId + ":" + houseId + ":" + req.robotId();
        var cached = fresh(admissions.get(key), movement);
        if (cached != null) return cached.robotId();
        synchronized (admissionRefresh) {
            cached = fresh(admissions.get(key), movement);
            if (cached != null) return cached.robotId();
            Long robotId;
            boolean missionChecked = false;
            try {
                access.member(accountId, houseId);
                var robot = req.robotId() == null
                        ? robots.findByHouseHouseIdOrderByRobotId(houseId).stream().findFirst().orElseThrow(() ->
                            new ApiException(HttpStatus.NOT_FOUND, "ROBOT_NOT_FOUND", "House chưa có Robot."))
                        : robots.findByRobotIdAndHouseHouseId(req.robotId(), houseId).orElseThrow(() ->
                            new ApiException(HttpStatus.NOT_FOUND, "ROBOT_NOT_FOUND", "Robot không thuộc House."));
                robotId = robot.getRobotId();
                if (movement) {
                    if (motionOwned(robotId)) throw robotBusy();
                    missionChecked = true;
                }
            } catch (ApiException error) {
                admissions.remove(key);
                throw error;
            } catch (RuntimeException error) {
                admissions.remove(key);
                log.warn("Teleop admission check failed: {}", error.getClass().getSimpleName());
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TELEOP_UNAVAILABLE",
                        "Không kiểm tra được quyền điều khiển Robot; Teleop bị từ chối.");
            }
            // A Mission fence raised during this check invalidates its Mission answer.
            if (missionChecked && missionFences.containsKey(robotId)) missionChecked = false;
            admissions.put(key, new Admission(robotId, nanos.getAsLong(), missionChecked));
            if (admissions.size() > MAX_SESSIONS) admissions.clear();
            return robotId;
        }
    }

    private Admission fresh(Admission admission, boolean movement) {
        if (admission == null || nanos.getAsLong() - admission.checkedAt() > ADMISSION_TTL_NANOS) return null;
        return movement && !admission.missionChecked() ? null : admission;
    }

    private boolean motionOwned(Long robotId) {
        try {
            return missions.existsByRobotRobotIdAndStatusIn(robotId, MOTION_OWNED);
        } catch (ApiException error) {
            throw error;
        } catch (RuntimeException error) {
            log.warn("Teleop Mission ownership check failed: {}", error.getClass().getSimpleName());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TELEOP_UNAVAILABLE",
                    "Không kiểm tra được quyền điều khiển Robot; Teleop bị từ chối.");
        }
    }

    /** sentAt is the Backend ingress instant, never the publication instant. */
    private String payload(TeleopRequest req, double lx, double az, long ingressNanos) {
        var sentAt = Instant.now().minusNanos(Math.max(0L, nanos.getAsLong() - ingressNanos));
        var node = json.createObjectNode()
                .put("schemaVersion", 2)
                .put("type", "TELEOP")
                .put("robotId", "hsmibot")
                .put("sessionId", req.sessionId())
                .put("sequence", req.sequence())
                .put("sentAt", sentAt.toString())
                .put("expiresAt", sentAt.plusNanos(FRAME_TTL_NANOS).toString());
        var lin = node.putObject("linear");
        lin.put("x", lx).put("y", 0.0).put("z", 0.0);
        var ang = node.putObject("angular");
        ang.put("x", 0.0).put("y", 0.0).put("z", az);
        return node.toString();
    }

    /**
     * Backend ingress-to-MQTT-egress for one velocity frame, from a monotonic clock, including any wait
     * in the inbound queue. Reported as p50/p95 over a window so a 10 Hz hold does not produce a log line
     * per frame, and never with a command payload or session identity. It is one hop of the chain: it is
     * not the press-to-motion figure, which no single clock on this host can measure.
     */
    private void sampleLatency(long elapsedNanos) {
        synchronized (latencyNanos) {
            latencyNanos[latencySamples] = elapsedNanos;
            // Wraps instead of counting up, so a long driving session cannot overflow the index.
            latencySamples = (latencySamples + 1) % LATENCY_WINDOW;
            if (latencySamples != 0) return;
            var sorted = latencyNanos.clone();
            java.util.Arrays.sort(sorted);
            log.info("TELEOP_DISPATCH_LATENCY samples={} p50Micros={} p95Micros={} maxMicros={}",
                    LATENCY_WINDOW, sorted[LATENCY_WINDOW / 2] / 1000,
                    sorted[(int) (LATENCY_WINDOW * 0.95)] / 1000, sorted[LATENCY_WINDOW - 1] / 1000);
        }
    }

    public void acceptAck(byte[] payload, boolean retained, int qos) {
        if (retained || qos != 1 || payload == null || payload.length > 4096) return;
        try {
            var node = json.readTree(payload);
            String session = node.path("sessionId").asText("");
            long sequence = node.path("sequence").asLong(-1);
            boolean accepted = node.path("accepted").asBoolean(false);
            String status = node.path("status").asText("");
            if (node.path("schemaVersion").asInt() != 2 || !"TELEOP_ACK".equals(node.path("type").asText()) ||
                    !"hsmibot".equals(node.path("robotId").asText()) || !sessionHouses.containsKey(session) ||
                    sequence < 0 || status.isBlank() || status.length() > 80) return;
            var updated = acknowledgements.compute(session, (key, old) -> old == null || sequence >= old.sequence()
                    ? new TeleopStatus(session, sequence, accepted, status, Instant.now()) : old);
            var sessionInfo = sessionHouses.get(session);
            var publisher = realtimePublishers == null ? null : realtimePublishers.getIfAvailable();
            if (sessionInfo != null && publisher != null && updated != null && updated.sequence() == sequence) {
                publisher.teleopAck(sessionInfo.houseId(), session, sequence, accepted, status, null, null);
            }
        } catch (Exception ignored) {
            log.warn("Invalid Teleop ACK discarded");
        }
    }

    public void publishError(Long houseId, String sessionId, long sequence, String errorCode, String message) {
        var publisher = realtimePublishers == null ? null : realtimePublishers.getIfAvailable();
        if (publisher != null) {
            publisher.teleopAck(houseId, sessionId, sequence, false, errorCode, errorCode, message);
        }
    }

    @Transactional(readOnly = true)
    public TeleopStatus status(Long accountId, Long houseId, String sessionId) {
        access.member(accountId, houseId);
        var session = sessionHouses.get(sessionId);
        if (session == null || !houseId.equals(session.houseId())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TELEOP_SESSION_NOT_FOUND", "Không tìm thấy phiên Teleop.");
        }
        return acknowledgements.getOrDefault(sessionId,
                new TeleopStatus(sessionId, -1, false, "PENDING", Instant.now()));
    }

    /** Drop idle sessions, then the oldest ones, so neither map can grow without bound. */
    private void retainRecentSessions(Instant now) {
        if (sessionHouses.size() <= MAX_SESSIONS) return;
        var cutoff = now.minus(SESSION_RETENTION);
        sessionHouses.entrySet().stream()
                .filter(entry -> entry.getValue().seenAt().isBefore(cutoff))
                .toList().forEach(this::forget);
        int excess = sessionHouses.size() - MAX_SESSIONS;
        if (excess <= 0) return;
        sessionHouses.entrySet().stream()
                .sorted(Comparator.comparing(entry -> entry.getValue().seenAt()))
                .limit(excess).toList().forEach(this::forget);
    }

    private void forget(Map.Entry<String, Session> entry) {
        if (sessionHouses.remove(entry.getKey(), entry.getValue())) {
            acknowledgements.remove(entry.getKey());
            highWater.remove(entry.getKey());
        }
    }

    private record Session(Long houseId, Instant seenAt) {}
    private record Control(Long accountId, Long houseId, String sessionId, long sequence, Instant deadline) {}
    private record Admission(Long robotId, long checkedAt, boolean missionChecked) {}
    public record Dispatch(Long robotId) {}
    public record TeleopStatus(String sessionId, long sequence, boolean accepted, String status, Instant observedAt) {}
}
