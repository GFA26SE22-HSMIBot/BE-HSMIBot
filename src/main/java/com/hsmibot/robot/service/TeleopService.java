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
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class TeleopService {
    private static final Logger log = LoggerFactory.getLogger(TeleopService.class);
    /** Every Web page load opens a new session id, so both session maps must stay bounded. */
    private static final int MAX_SESSIONS = 256;
    private static final Duration SESSION_RETENTION = Duration.ofMinutes(5);
    /** Mission states in which the Robot already holds, or may still hold, motion authority. */
    private static final List<String> MOTION_OWNED = List.of("RUNNING", "CANCEL_REQUESTED", "RECONCILING");
    /**
     * How long a Mission-ownership check covers the frames that follow it on the fast path. A held
     * key renews every 100 ms, so querying the database for each frame put a round trip inside the
     * operator's press-to-move latency. The Gateway refuses Teleop outright while a navigation owns
     * motion (NAVIGATION_ACTIVE), so this check is defence in depth and does not need to be per frame.
     */
    private static final Duration MISSION_RECHECK = Duration.ofMillis(1000);
    /** Ingress-to-publish samples, reported as p50/p95 instead of one line per velocity frame. */
    private static final int LATENCY_WINDOW = 64;
    private final HouseAccess access;
    private final RobotRepository robots;
    private final MissionRepository missions;
    private final MqttSettings mqttSettings;
    private final ObjectProvider<MqttWire> mqttWires;
    private final ObjectProvider<HouseRealtimePublisher> realtimePublishers;
    private final JsonMapper json = JsonMapper.builder().build();

    private final ConcurrentHashMap<Long, Control> controls = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Session> sessionHouses = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, TeleopStatus> acknowledgements = new ConcurrentHashMap<>();
    private final long[] latencyNanos = new long[LATENCY_WINDOW];
    private int latencySamples;

    public TeleopService(HouseAccess access, RobotRepository robots, MissionRepository missions,
                         MqttSettings mqttSettings, ObjectProvider<MqttWire> mqttWires) {
        this(access, robots, missions, mqttSettings, mqttWires, null);
    }

    @Autowired
    public TeleopService(HouseAccess access, RobotRepository robots, MissionRepository missions,
                         MqttSettings mqttSettings, ObjectProvider<MqttWire> mqttWires,
                         ObjectProvider<HouseRealtimePublisher> realtimePublishers) {
        this.access = access;
        this.robots = robots;
        this.missions = missions;
        this.mqttSettings = mqttSettings;
        this.mqttWires = mqttWires;
        this.realtimePublishers = realtimePublishers;
    }

    /**
     * Deliberately not {@code @Transactional}: a held key sends a frame every 100 ms, and the fast path
     * must reach MQTT without opening a database transaction. {@link HouseAccess#member} and the
     * repositories below carry their own read-only transactions for the frames that do touch the database.
     */
    public Dispatch dispatchTeleop(Long accountId, Long houseId, TeleopRequest req) {
        long startedNanos = System.nanoTime();
        double lx = req.linearX();
        double az = req.angularZ();
        if (!Double.isFinite(lx) || !Double.isFinite(az) || Math.abs(lx) > 0.5001 || Math.abs(az) > 0.5001) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VELOCITY_LIMIT_EXCEEDED",
                    "Vận tốc vượt quá hard ceiling (|linear.x| <= 0.50 m/s, |angular.z| <= 0.50 rad/s).");
        }

        var now = Instant.now();
        boolean stop = lx == 0.0 && az == 0.0;
        var activeControl = (!stop && req.robotId() != null) ? controls.get(req.robotId()) : null;
        boolean fastPath = activeControl != null
                && activeControl.deadline().isAfter(now)
                && activeControl.accountId().equals(accountId)
                && activeControl.houseId().equals(houseId)
                && activeControl.sessionId().equals(req.sessionId());

        Long robotId;
        if (fastPath) {
            robotId = req.robotId();
        } else {
            access.member(accountId, houseId);
            var robot = req.robotId() == null
                    ? robots.findByHouseHouseIdOrderByRobotId(houseId).stream().findFirst().orElseThrow(() ->
                        new ApiException(HttpStatus.NOT_FOUND, "ROBOT_NOT_FOUND", "House chưa có Robot."))
                    : robots.findByRobotIdAndHouseHouseId(req.robotId(), houseId).orElseThrow(() ->
                        new ApiException(HttpStatus.NOT_FOUND, "ROBOT_NOT_FOUND", "Robot không thuộc House."));
            robotId = robot.getRobotId();
        }

        // Only an execution that already owns motion excludes Teleop. A QUEUED Mission has sent the
        // Robot nothing yet, so it never blocks manual driving; if it starts while Teleop is live the
        // Gateway defers its dispatch until the Teleop authority is released.
        // On the fast path the check is reused for MISSION_RECHECK rather than run per frame; the first
        // frame of a press, any slow-path frame and every frame after the window always query again.
        boolean missionChecked = false;
        boolean covered = fastPath && activeControl.missionCheckedAt() != null
                && activeControl.missionCheckedAt().plus(MISSION_RECHECK).isAfter(now);
        if (!stop && !covered) {
            if (missions.existsByRobotRobotIdAndStatusIn(robotId, MOTION_OWNED)) {
                throw new ApiException(HttpStatus.CONFLICT, "ROBOT_BUSY",
                        "Robot đang chạy Mission; Teleop không được tranh quyền Navigation.");
            }
            missionChecked = true;
        }
        final Instant missionCheckedAt = missionChecked ? now
                : (covered ? activeControl.missionCheckedAt() : null);

        controls.compute(robotId, (id, old) -> {
            if (stop) return null;
            if (old != null && old.deadline().isAfter(now) &&
                    (!old.accountId().equals(accountId) || !old.sessionId().equals(req.sessionId()))) {
                throw new ApiException(HttpStatus.CONFLICT, "TELEOP_SESSION_BUSY",
                        "Robot đang được điều khiển bởi một phiên Teleop khác.");
            }
            if (old != null && old.sessionId().equals(req.sessionId()) && req.sequence() <= old.sequence()) {
                throw new ApiException(HttpStatus.CONFLICT, "TELEOP_SEQUENCE_REPLAY",
                        "Lệnh Teleop cũ hoặc trùng đã bị từ chối.");
            }
            return new Control(accountId, houseId, req.sessionId(), req.sequence(), now.plusMillis(350),
                    missionCheckedAt);
        });
        sessionHouses.put(req.sessionId(), new Session(houseId, now));
        retainRecentSessions(now);

        // Build wire payload
        var node = json.createObjectNode()
                .put("schemaVersion", 2)
                .put("type", "TELEOP")
                .put("robotId", "hsmibot")
                .put("sessionId", req.sessionId())
                .put("sequence", req.sequence())
                .put("sentAt", now.toString())
                .put("expiresAt", now.plus(350, ChronoUnit.MILLIS).toString());
        var lin = node.putObject("linear");
        lin.put("x", lx).put("y", 0.0).put("z", 0.0);
        var ang = node.putObject("angular");
        ang.put("x", 0.0).put("y", 0.0).put("z", az);

        String payload = node.toString();

        var wire = mqttWires.getIfAvailable();
        if (wire == null || !wire.ready()) {
            if (!stop) controls.remove(robotId);
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TELEOP_UNAVAILABLE",
                    "Kênh MQTT tới Robot chưa sẵn sàng.");
        }
        try { wire.publish(mqttSettings.teleop(), payload, 1); }
        catch (RuntimeException error) {
            if (!stop) controls.remove(robotId);
            log.warn("Teleop MQTT publication failed");
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TELEOP_UNAVAILABLE",
                    "Không thể chuyển lệnh Teleop tới Robot.");
        }
        sampleLatency(System.nanoTime() - startedNanos, fastPath);
        return new Dispatch(robotId);
    }

    /**
     * Backend ingress-to-MQTT-egress for one velocity frame, from a monotonic clock. Reported as
     * p50/p95 over a window so a 10 Hz hold does not produce a log line per frame, and never with a
     * command payload or session identity. It is one hop of the chain: it is not the press-to-motion
     * figure, which no single clock on this host can measure.
     */
    private void sampleLatency(long elapsedNanos, boolean fastPath) {
        synchronized (latencyNanos) {
            latencyNanos[latencySamples] = elapsedNanos;
            // Wraps instead of counting up, so a long driving session cannot overflow the index.
            latencySamples = (latencySamples + 1) % LATENCY_WINDOW;
            if (latencySamples != 0) return;
            var sorted = latencyNanos.clone();
            java.util.Arrays.sort(sorted);
            log.info("TELEOP_DISPATCH_LATENCY samples={} p50Micros={} p95Micros={} maxMicros={} fastPath={}",
                    LATENCY_WINDOW, sorted[LATENCY_WINDOW / 2] / 1000,
                    sorted[(int) (LATENCY_WINDOW * 0.95)] / 1000, sorted[LATENCY_WINDOW - 1] / 1000, fastPath);
        }
    }

    /** True while a non-stop Teleop command still holds its short control window for this Robot. */
    public boolean controlActive(Long robotId) {
        var control = robotId == null ? null : controls.get(robotId);
        return control != null && control.deadline().isAfter(Instant.now());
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
        if (sessionHouses.remove(entry.getKey(), entry.getValue())) acknowledgements.remove(entry.getKey());
    }

    private record Session(Long houseId, Instant seenAt) {}
    private record Control(Long accountId, Long houseId, String sessionId, long sequence, Instant deadline,
                           Instant missionCheckedAt) {}
    public record Dispatch(Long robotId) {}
    public record TeleopStatus(String sessionId, long sequence, boolean accepted, String status, Instant observedAt) {}
}
