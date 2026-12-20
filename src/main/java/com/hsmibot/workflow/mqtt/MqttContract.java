package com.hsmibot.workflow.mqtt;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.workflow.entity.GatewayCommand;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.util.Set;

/** Shared wire contract is also published in docs/mqtt-v2.schema.json. No transport secrets in JSON. */
@Component
public class MqttContract {
    public static final String ROBOT = "hsmibot";
    /** The only FAILED error a Robot emits for a Backend CANCEL; it maps to CANCELLED, never to a wire status. */
    public static final String CANCELED_BY_BACKEND = "CANCELED_BY_BACKEND";
    public static final String PATH_BLOCKED = "PATH_BLOCKED";
    public static final String PATROL_ALL_BLOCKED = "PATROL_ALL_BLOCKED";
    public static final String STUCK_NO_ESCAPE = "STUCK_NO_ESCAPE";
    public static final java.util.Set<String> NAVIGATION_OBSTACLE_ERRORS = java.util.Set.of(
            PATH_BLOCKED, PATROL_ALL_BLOCKED, STUCK_NO_ESCAPE,
            "NAVIGATION_EXECUTION_TIMEOUT", "NAV2_EXECUTION_FAILED", "PATROL_NAVIGATION_NOT_READY");
    private static final Set<String> TELEMETRY = Set.of("schemaVersion","type","robotId","bootId","sequence","sentAt",
            "pose","batteryMillivolts","navigation");
    // The robot omits "plan" (never null) when Nav2 has no fresh global plan, and "environment"
    // (null when the Arduino link gave no usable sample) when it has no environment source at all.
    private static final Set<String> TELEMETRY_OPTIONAL = Set.of("plan","environment","localization","mode","teleop","host");
    private static final Set<String> HOST = Set.of("ageMs","hostname","model","serial","cpuCount","cpuPercent","cpuTempC","memoryPercent","uptimeSeconds");
    public static final String HOSTNAME = "[A-Za-z0-9][A-Za-z0-9._-]{0,62}";
    public static final String HOST_SERIAL = "[0-9a-f]{8,32}";
    public static final String HOST_MODEL = "[ -~]{1,80}";
    private static final Set<String> TELEOP_CAPS = Set.of("maxLinearSpeed","maxAngularSpeed");
    private static final Set<String> LOCALIZATION = Set.of("status","startPose","amcl","ageMs","covariance");
    private static final Set<String> MODE = Set.of("mode","state","activeMap","previousMap","maps","lastRequestId","lastResult","ageMs");
    public static final String MAP_STEM = "[A-Za-z][A-Za-z0-9_-]{0,63}";
    public static final String SHA256 = "[0-9a-f]{64}";
    public static final int MODE_MAPS_MAX = 32;
    public static final double COVARIANCE_MAX = 100;
    public static final Set<String> OPERATIONS = Set.of("SET_INITIAL_POSE","CONFIRM_LOCALIZATION","AUTO_LOCALIZE",
            "START_MAPPING","STOP_MAPPING","SAVE_MAP","APPLY_MAP","ROLLBACK_MAP","RESTART_GATEWAY");
    private static final Set<String> OPERATION_ACK = Set.of("schemaVersion","type","robotId","requestId","operation","accepted","status","observedAt");
    public static final String REQUEST_ID = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    public static final int PLAN_MAX_POINTS = 32;
    /** Same bound as the READ_ENVIRONMENT output: the wire carries the raw ADC count unscaled. */
    public static final int ENVIRONMENT_RAW_MAX = 65535;
    private static final Set<String> ENVIRONMENT = Set.of("ageMs","mq2RawAdc","mq135RawAdc","temperatureC","humidityPct");
    /** Additive MQ ppm estimates; omit when the Robot has no calibration config. */
    private static final Set<String> ENVIRONMENT_OPTIONAL = Set.of("mq2","mq135","mq2Adc","mq135Adc");
    private static final Set<String> GAS_ESTIMATE = Set.of("gas","calibrationStatus","ppm");
    private static final Set<String> GAS_ESTIMATE_OPTIONAL = Set.of(
            "rsOhm","rsOverR0","measurementStatus");
    private static final Set<String> GAS_CALIBRATION = Set.of(
            "READY","CALIBRATED","UNCALIBRATED","WARMING_UP","INVALID",
            "MISSING_HARDWARE_CONFIG","INVALID_ADC","OUT_OF_RANGE","BELOW_RANGE");
    private static final Set<String> GAS_MEASUREMENT = Set.of(
            "READY","BELOW_RANGE","OUT_OF_RANGE","UNAVAILABLE");
    private final JsonMapper json;
    public MqttContract(JsonMapper json) { this.json = json; }

    private static JsonNode strict(byte[] payload) {
        if (payload.length == 0 || payload.length > 4096) throw invalid();
        try {
            // Reject duplicate JSON properties, coercions, unknown fields and trailing JSON.
            return JsonMapper.builder().enable(tools.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .enable(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build().readTree(payload);
        } catch (Exception e) { throw invalid(); }
    }

    public JsonNode parse(byte[] payload, String expectedType) {
        final JsonNode n = strict(payload);
        Set<String> fields = "COMMAND_ACK".equals(expectedType)
                ? Set.of("schemaVersion","type","robotId","commandId","missionId","missionStepId","status")
                : Set.of("schemaVersion","type","robotId","commandId","missionId","missionStepId","status","output","error");
        if (!n.isObject() || !n.propertyNames().equals(fields)
                || !n.path("schemaVersion").isIntegralNumber() || !n.path("schemaVersion").canConvertToInt() || n.path("schemaVersion").asInt() != 2
                || !expectedType.equals(n.path("type").asText()) || !ROBOT.equals(n.path("robotId").asText())) throw invalid();
        for (String key : Set.of("commandId","missionId","missionStepId"))
            if (!n.path(key).isIntegralNumber() || !n.path(key).canConvertToLong() || n.path(key).asLong() <= 0) throw invalid();
        if ("COMMAND_ACK".equals(expectedType)) {
            if (!"RECEIVED".equals(n.path("status").asText())) throw invalid();
        } else if ("SUCCEEDED".equals(n.path("status").asText())) {
            // Shape only; the persisted command decides which action's output is acceptable.
            if (successAction(n.path("output")) == null || !n.path("error").isNull()) throw invalid();
        } else if ("FAILED".equals(n.path("status").asText())) {
            if (!n.path("output").isNull() || !n.path("error").isTextual()
                    || n.path("error").asText().isBlank() || n.path("error").asText().codePointCount(0,n.path("error").asText().length()) > 256) throw invalid();
        } else throw invalid();
        return n;
    }

    /** The action whose exact success output this is (WAIT carries none), or null for any other shape. */
    public static String successAction(JsonNode out) {
        if (!out.isObject()) return null;
        if (out.size() == 1 && integer(out.path("duration_seconds"), WAIT_MIN_SECONDS, WAIT_MAX_SECONDS, false)) return "WAIT";
        String action = out.path("action").asText();
        boolean valid = switch (action) {
            case "MOVE_TO_POINT" -> out.size() == 1;
            case "PATROL_ZONE" -> out.propertyNames().equals(Set.of("action","person_detected","stops"))
                    && out.path("person_detected").isBoolean() && patrolStops(out.path("stops"), out.path("person_detected").asBoolean());
            case "READ_ENVIRONMENT" -> out.propertyNames().equals(Set.of("action","sensors","sample_count","smoke","temperature","humidity","air_quality_raw"))
                    && sensors(out.path("sensors")) && integer(out.path("sample_count"), 1, 601, false)
                    && integer(out.path("smoke"), 0, 65535, true) && number(out.path("temperature"), -50, 150, true)
                    && number(out.path("humidity"), 0, 100, true) && integer(out.path("air_quality_raw"), 0, 65535, true);
            case "ANALYZE_VISION" -> (out.propertyNames().equals(VISION) || out.propertyNames().equals(VISION_EVIDENCE))
                    && VISION_MODES.contains(out.path("mode").asText()) && out.path("mode").isTextual()
                    && (out.path("detected").isNull() || out.path("detected").isBoolean())
                    && integer(out.path("count"), 0, 1000, true) && number(out.path("max_confidence"), 0, 1, true)
                    && (out.path("recognition_status").isNull() || Set.of("KNOWN","UNKNOWN","UNVERIFIED").contains(out.path("recognition_status").asText()) && out.path("recognition_status").isTextual())
                    && (out.path("person_id").isNull() || out.path("person_id").isTextual() && !out.path("person_id").asText().isEmpty() && out.path("person_id").asText().length() <= 64)
                    && (out.path("unknown_person").isNull() || out.path("unknown_person").isBoolean())
                    // Evidence exists exactly when a person was detected; the command decides whether it is allowed.
                    && (!out.has("evidence") || "PERSON_DETECTION".equals(out.path("mode").asText()) && evidence(out.path("evidence"))
                        && out.path("evidence").isNull() != (out.path("detected").isBoolean() && out.path("detected").asBoolean()));
            case "PLAY_AUDIO" -> out.propertyNames().equals(Set.of("action","mode","backend")) && "TTS".equals(out.path("mode").asText())
                    && Set.of("WONDERECHO_PRESET","ESPEAK_NG_ALSA").contains(out.path("backend").asText()) && out.path("backend").isTextual();
            case "CAPTURE_MEDIA" -> {
                boolean video = "VIDEO".equals(out.path("mode").asText());
                yield out.propertyNames().equals(Set.of("action","mode","media_id","mime_type","size_bytes","duration_seconds","upload_status"))
                    && out.path("mode").isTextual() && (video || "SNAPSHOT".equals(out.path("mode").asText()))
                    && integer(out.path("media_id"), 1, Long.MAX_VALUE, false)
                    && out.path("mime_type").isTextual() && (video ? VIDEO_MIME : IMAGE_MIME).contains(out.path("mime_type").asText())
                    && integer(out.path("size_bytes"), 1, MEDIA_MAX_BYTES, false)
                    && (video ? number(out.path("duration_seconds"), 0, 60, false) : out.path("duration_seconds").isNull())
                    && "AVAILABLE".equals(out.path("upload_status").asText()) && out.path("upload_status").isTextual();
            }
            default -> false;
        };
        return valid ? action : null;
    }
    private static final Set<String> VISION = Set.of("action","mode","detected","count","max_confidence","recognition_status","person_id","unknown_person");
    private static final Set<String> VISION_EVIDENCE = Set.of("action","mode","detected","count","max_confidence","recognition_status","person_id","unknown_person","evidence");
    public static final Set<String> FACE_STATUS = Set.of("USABLE_FACE","NO_USABLE_FACE","NOT_ASSESSED");
    public static final int EVIDENCE_MAX_IMAGES = 3;
    /** Robot BEST_SHOT summary: references to uploaded JPEGs only, never image bytes or biometric data. */
    private static boolean evidence(JsonNode v) {
        if (v.isNull()) return true;
        var media = v.path("media");
        if (!v.isObject() || !v.propertyNames().equals(Set.of("capture_mode","face_status","frames","media"))
                || !"BEST_SHOT".equals(v.path("capture_mode").asText()) || !v.path("capture_mode").isTextual()
                || !v.path("face_status").isTextual() || !FACE_STATUS.contains(v.path("face_status").asText())
                || !integer(v.path("frames"), 1, 1000, false)
                || !media.isArray() || media.isEmpty() || media.size() > EVIDENCE_MAX_IMAGES) return false;
        var ids = new java.util.HashSet<Long>();
        for (var m : media)
            if (!m.isObject() || !m.propertyNames().equals(Set.of("media_id","size_bytes","face_count","face_score"))
                    || !integer(m.path("media_id"), 1, Long.MAX_VALUE, false) || !ids.add(m.path("media_id").asLong())
                    || !integer(m.path("size_bytes"), 1, MEDIA_MAX_BYTES, false) || !integer(m.path("face_count"), 0, 100, false)
                    || !number(m.path("face_score"), 0, 1, true)) return false;
        return true;
    }
    public static final int PATROL_MAX_STOPS = 16;
    private static final Set<String> PATROL_STOP = Set.of("smoke","temperature","humidity","air_quality_raw","person_count","media_id");
    private static final Set<String> PATROL_STOP_STATUS = Set.of("REACHED", "SKIPPED_BLOCKED");
    /**
     * One entry per patrol waypoint, in order: its environment sample and person check (null where the Robot could not
     * read them) and the uploaded image, which exists only where a person was seen. Optional status marks a skipped stop.
     */
    private static boolean patrolStops(JsonNode stops, boolean detected) {
        if (!stops.isArray() || stops.isEmpty() || stops.size() > PATROL_MAX_STOPS) return false;
        boolean seen = false;
        for (var s : stops) {
            if (!s.isObject()) return false;
            var names = s.propertyNames();
            if (!names.containsAll(PATROL_STOP) || names.size() > PATROL_STOP.size() + 1) return false;
            if (names.size() == PATROL_STOP.size() + 1 && (!names.contains("status") || !s.path("status").isTextual()
                    || !PATROL_STOP_STATUS.contains(s.path("status").asText()))) return false;
            if (!integer(s.path("smoke"), 0, 65535, true) || !number(s.path("temperature"), -50, 150, true)
                    || !number(s.path("humidity"), 0, 100, true) || !integer(s.path("air_quality_raw"), 0, 65535, true)
                    || !integer(s.path("person_count"), 0, 1000, true) || !integer(s.path("media_id"), 1, Long.MAX_VALUE, true)) return false;
            String status = s.path("status").isTextual() ? s.path("status").asText() : "REACHED";
            if ("SKIPPED_BLOCKED".equals(status) && (s.path("smoke").isIntegralNumber() || s.path("temperature").isNumber()
                    || s.path("humidity").isNumber() || s.path("air_quality_raw").isIntegralNumber()
                    || s.path("person_count").isIntegralNumber() || s.path("media_id").isIntegralNumber())) return false;
            boolean person = s.path("person_count").isIntegralNumber() && s.path("person_count").asLong() > 0;
            if (!s.path("media_id").isNull() && !person) return false;
            seen |= person;
        }
        return seen == detected;
    }
    public static final Set<String> SENSORS = Set.of("SMOKE","TEMPERATURE","HUMIDITY","AIR_QUALITY");
    public static final Set<String> VISION_MODES = Set.of("PERSON_DETECTION","FACE_DETECTION","FACE_RECOGNITION","MOTION");
    public static final Set<String> IMAGE_MIME = Set.of("image/jpeg");
    public static final Set<String> VIDEO_MIME = Set.of("video/mp4","video/webm");
    /** Same bound as app.media.max-size: the Robot uploads the bytes over HTTPS before reporting success. */
    public static final long MEDIA_MAX_BYTES = 26214400L;
    private static boolean sensors(JsonNode v) {
        if (!v.isArray() || v.isEmpty() || v.size() > 4) return false;
        var seen = new java.util.HashSet<String>();
        for (var s : v) if (!s.isTextual() || !SENSORS.contains(s.asText()) || !seen.add(s.asText())) return false;
        return true;
    }
    private static boolean integer(JsonNode v, long min, long max, boolean nullable) {
        if (v.isNull()) return nullable;
        return v.isIntegralNumber() && v.canConvertToLong() && v.asLong() >= min && v.asLong() <= max;
    }
    private static boolean nullableMatch(JsonNode v, String pattern) {
        return v.isNull() || v.isTextual() && v.asText().matches(pattern);
    }
    private static boolean number(JsonNode v, double min, double max, boolean nullable) {
        if (v.isNull()) return nullable;
        return v.isNumber() && Double.isFinite(v.asDouble()) && v.asDouble() >= min && v.asDouble() <= max;
    }
    private static boolean environmentFields(java.util.Collection<String> names) {
        if (!names.containsAll(ENVIRONMENT)) return false;
        for (String name : names) if (!ENVIRONMENT.contains(name) && !ENVIRONMENT_OPTIONAL.contains(name)) return false;
        return true;
    }
    /** Missing node = older Robot; present object must declare gas + calibrationStatus + ppm. */
    private static boolean gasEstimate(JsonNode v) {
        if (v.isMissingNode()) return true;
        if (!v.isObject()) return false;
        var names = v.propertyNames();
        if (!names.containsAll(GAS_ESTIMATE)) return false;
        for (String name : names) if (!GAS_ESTIMATE.contains(name) && !GAS_ESTIMATE_OPTIONAL.contains(name)) return false;
        if (!v.path("gas").isTextual()) return false;
        String gas = v.path("gas").asText();
        if (gas.isEmpty() || gas.length() > 32) return false;
        if (!text(v.path("calibrationStatus"), GAS_CALIBRATION)) return false;
        String cal = v.path("calibrationStatus").asText();
        String measurement = null;
        if (v.has("measurementStatus") && !v.path("measurementStatus").isNull()) {
            if (!text(v.path("measurementStatus"), GAS_MEASUREMENT)) return false;
            measurement = v.path("measurementStatus").asText();
        }
        // In-band READY or extrapolated BELOW/OUT_OF_RANGE may carry a calculated ppm.
        boolean displayablePpm = "READY".equals(cal)
                || ("CALIBRATED".equals(cal) && (measurement == null
                || "READY".equals(measurement)
                || "BELOW_RANGE".equals(measurement)
                || "OUT_OF_RANGE".equals(measurement)));
        boolean requirePpm = "READY".equals(cal)
                || ("CALIBRATED".equals(cal) && (measurement == null || "READY".equals(measurement)));
        var ppm = v.path("ppm");
        if (requirePpm) {
            if (!number(ppm, 0, 1_000_000, false)) return false;
        } else if (displayablePpm && !ppm.isNull()) {
            if (!number(ppm, 0, 1_000_000, false)) return false;
        } else if (!ppm.isNull()) {
            return false;
        }
        if (v.has("rsOhm") && !number(v.path("rsOhm"), 0, 1e9, false)) return false;
        if (v.has("rsOverR0") && !number(v.path("rsOverR0"), 0, 1e6, false)) return false;
        // exclusiveMinimum in schema: reject non-positive when present
        if (v.has("rsOhm") && v.path("rsOhm").asDouble() <= 0) return false;
        if (v.has("rsOverR0") && v.path("rsOverR0").asDouble() <= 0) return false;
        return true;
    }

    public static boolean isNavigation(GatewayCommand c) {
        return "NAVIGATE".equals(c.getMissionStep().getStepType()) && "MOVE_TO_POINT".equals(c.getAction());
    }
    public static final int WAIT_MIN_SECONDS = 1, WAIT_MAX_SECONDS = 3600;
    /**
     * The WAIT duration of this command. Commands created before WAIT accepted a duration carry the whole StepView
     * (duration 1); newer ones carry {@code {"duration_seconds":N}}.
     */
    public int waitSeconds(GatewayCommand c) {
        var stored = json.readTree(c.getPayload());
        var d = stored.has("duration_seconds") ? stored.path("duration_seconds")
                : stored.path("staticConfig").has("duration_seconds") ? stored.path("staticConfig").path("duration_seconds")
                : stored.path("staticConfig").path("durationSeconds");
        if (d.isMissingNode() || d.isNull()) return WAIT_MIN_SECONDS;
        if (!integer(d, WAIT_MIN_SECONDS, WAIT_MAX_SECONDS, false)) throw invalid();
        return d.asInt();
    }
    public static boolean isWait(GatewayCommand c) {
        return "CONDITION".equals(c.getMissionStep().getStepType()) && "WAIT".equals(c.getAction());
    }
    /** The media_id the Backend reserved for this CAPTURE_MEDIA command. */
    public long captureMediaId(GatewayCommand c) {
        return captureInput(c).path("media_id").asLong();
    }
    /** PERSON_DETECTION commands that asked the Robot to capture and upload evidence (input {@code on_detect}). */
    public boolean evidenceRequested(GatewayCommand c) {
        return "SENSE_AND_DETECT".equals(c.getMissionStep().getStepType()) && "ANALYZE_VISION".equals(c.getAction())
                && captureInput(c).path("on_detect").isObject();
    }
    /** Every Media reserved for this command: its capture, its person evidence or one image per patrol waypoint. */
    public java.util.List<Long> reservedMedia(GatewayCommand c) {
        var input = captureInput(c); var ids = new java.util.ArrayList<Long>();
        if (input.path("media_id").isIntegralNumber()) ids.add(input.path("media_id").asLong());
        input.path("on_detect").path("media_ids").forEach(id -> ids.add(id.asLong()));
        for (var w : input.path("waypoints")) if (w.path("media_id").isIntegralNumber()) ids.add(w.path("media_id").asLong());
        return ids;
    }
    public JsonNode captureInput(GatewayCommand c) {
        var stored = json.readTree(c.getPayload());
        return stored.has("type") ? stored.path("input") : stored;
    }
    /** Navigation input is the payload until the first publication freezes the complete COMMAND body there. */
    public JsonNode navigationInput(GatewayCommand c) {
        var stored = json.readTree(c.getPayload());
        return NavigationPayload.validate(stored.has("type") ? stored.path("input") : stored);
    }
    public String command(GatewayCommand c) {
        var n = identity(c, "COMMAND");
        if (isNavigation(c)) {
            n.put("stepType", "NAVIGATE"); n.put("action", "MOVE_TO_POINT");
            n.set("input", navigationInput(c));
        } else if (isWait(c)) {
            n.put("stepType", "CONDITION"); n.put("action", "WAIT");
            n.putObject("input").put("duration_seconds", waitSeconds(c));
        } else {
            // Sensing/audio input was resolved by its handler at dispatch and is republished unchanged.
            n.put("stepType", c.getMissionStep().getStepType()); n.put("action", c.getAction());
            n.set("input", json.readTree(c.getPayload()));
        }
        n.put("expiresAt", c.getExpiresAt().atZone(java.time.ZoneOffset.UTC).toInstant().toString());
        return n.toString();
    }
    public String resultAck(GatewayCommand c) {
        return identity(c, "RESULT_ACK").put("status", "ACCEPTED").toString();
    }
    /** The whole Robot part of a Mission in one message: each element is the unchanged per-step COMMAND, in order. */
    public String workflow(com.hsmibot.mission.entity.Mission m, java.util.List<GatewayCommand> commands) {
        var n = json.createObjectNode().put("schemaVersion", 2).put("type", "WORKFLOW").put("robotId", ROBOT)
                .put("missionId", m.getMissionId());
        var missionMap = missionMap(m);
        if (missionMap != null) n.set("missionMap", missionMap);
        var list = n.putArray("commands");
        for (var c : commands) list.add(json.readTree(command(c)));
        return n.toString();
    }
    public JsonNode missionMap(com.hsmibot.mission.entity.Mission m) {
        String context = m.getContextJson();
        if (context == null || context.isBlank()) return null;
        var map = json.readTree(context).path("missionMap");
        return map.isObject() ? map : null;
    }

    /** Exactly the common identity: a CANCEL can only stop the identified execution. */
    public String cancel(GatewayCommand c) {
        return identity(c, "CANCEL").toString();
    }
    private tools.jackson.databind.node.ObjectNode identity(GatewayCommand c, String type) {
        return json.createObjectNode().put("schemaVersion", 2).put("type", type).put("robotId", ROBOT)
                .put("commandId", c.getCommandId()).put("missionId", c.getMissionStep().getMissionTask().getMission().getMissionId())
                .put("missionStepId", c.getMissionStep().getMissionStepId());
    }

    public JsonNode telemetry(byte[] payload) {
        var n = strict(payload);
        if (!n.isObject() || !telemetryFields(n.propertyNames())
                || !n.path("schemaVersion").isIntegralNumber() || n.path("schemaVersion").asInt() != 2
                || !"TELEMETRY".equals(n.path("type").asText()) || !ROBOT.equals(n.path("robotId").asText())
                || !n.path("bootId").isTextual() || !n.path("bootId").asText().matches("[0-9a-f]{32}")
                || !n.path("sequence").isIntegralNumber() || !n.path("sequence").canConvertToLong() || n.path("sequence").asLong() <= 0
                || !n.path("sentAt").isTextual()) throw invalid();
        try { java.time.Instant.parse(n.path("sentAt").asText()); } catch (Exception e) { throw invalid(); }
        var pose = n.path("pose");
        if (!pose.isNull()) {
            var poseFields = new java.util.HashSet<>(pose.propertyNames());
            poseFields.remove("source");
            if (!pose.isObject() || !poseFields.equals(Set.of("frameId","x","y","yaw","ageMs"))
                    || (pose.has("source") && !text(pose.path("source"), Set.of("AMCL", "ODOMETRY")))
                    || !"map".equals(pose.path("frameId").asText())
                    || !bounded(pose.path("x"), 1000) || !bounded(pose.path("y"), 1000) || !bounded(pose.path("yaw"), Math.PI + 1e-6)
                    || !pose.path("ageMs").isIntegralNumber() || pose.path("ageMs").asLong() < 0 || pose.path("ageMs").asLong() > 60000)
                throw invalid();
        }
        var battery = n.path("batteryMillivolts");
        if (!battery.isNull() && (!battery.isIntegralNumber() || battery.asLong() <= 0 || battery.asLong() > 65535)) throw invalid();
        var navigation = n.path("navigation");
        if (!navigation.isNull() && (!navigation.isObject() || !navigation.propertyNames().equals(Set.of("armed","faulted","graphReady"))
                || !navigation.path("armed").isBoolean() || !navigation.path("faulted").isBoolean()
                || !navigation.path("graphReady").isBoolean())) throw invalid();
        if (n.has("environment")) {
            var env = n.path("environment");
            // A present object is one Arduino line: every sensor shares its ageMs, and a null value is
            // that sensor reporting nothing. Absent key or null means the Robot has no usable sample.
            // Optional mq2/mq135 ppm blocks are additive; older Robots omit them and stay valid.
            if (!env.isNull() && (!env.isObject() || !environmentFields(env.propertyNames())
                    || !integer(env.path("ageMs"), 0, 60000, false)
                    || !integer(env.path("mq2RawAdc"), 0, ENVIRONMENT_RAW_MAX, true)
                    || !integer(env.path("mq135RawAdc"), 0, ENVIRONMENT_RAW_MAX, true)
                    || env.has("mq2Adc") != env.has("mq135Adc")
                    || env.has("mq2Adc") && (!integer(env.path("mq2Adc"), 0, 1023, true)
                        || !integer(env.path("mq135Adc"), 0, 1023, true))
                    || !number(env.path("temperatureC"), -50, 150, true)
                    || !number(env.path("humidityPct"), 0, 100, true)
                    || !gasEstimate(env.path("mq2")) || !gasEstimate(env.path("mq135")))) throw invalid();
        }
        if (n.has("localization")) {
            var loc = n.path("localization"); var cov = loc.path("covariance");
            // Display only: null is a configured source with no fresh status; it never grants execution authority.
            if (!loc.isNull() && (!loc.isObject() || !localizationFields(loc.propertyNames())
                    || loc.has("missionId") && (!positiveLong(loc.path("missionId")) || !"UNVERIFIED".equals(loc.path("status").asText()))
                    || !text(loc.path("status"), Set.of("READY","UNVERIFIED"))
                    || !text(loc.path("startPose"), Set.of("CONFIGURED","UNCONFIGURED","INVALID"))
                    || !text(loc.path("amcl"), Set.of("ACTIVE","INACTIVE"))
                    || !integer(loc.path("ageMs"), 0, 60000, false)
                    || !cov.isNull() && (!cov.isObject() || !cov.propertyNames().equals(Set.of("x","y","yaw"))
                        || !number(cov.path("x"), 0, COVARIANCE_MAX, false) || !number(cov.path("y"), 0, COVARIANCE_MAX, false)
                        || !number(cov.path("yaw"), 0, COVARIANCE_MAX, false)))) throw invalid();
        }
        if (n.has("mode")) {
            var mode = n.path("mode"); var maps = mode.path("maps");
            // Display and admission hint only: the Robot Mode Manager stays the authority for its mode.
            if (!mode.isNull() && (!mode.isObject() || !modeFields(mode.propertyNames())
                    || mode.has("activeMapSha256") && !nullableMatch(mode.path("activeMapSha256"), SHA256)
                    || mode.has("driveMode") && !nullableText(mode.path("driveMode"), Set.of("AUTO","MANUAL"))
                    || !text(mode.path("mode"), Set.of("NAVIGATION","MAPPING"))
                    || !text(mode.path("state"), Set.of("ACTIVE","SWITCHING","FAILED"))
                    || !nullableMatch(mode.path("activeMap"), MAP_STEM) || !nullableMatch(mode.path("previousMap"), MAP_STEM)
                    || !maps.isArray() || maps.size() > MODE_MAPS_MAX
                    || !nullableMatch(mode.path("lastRequestId"), REQUEST_ID)
                    || !nullableMatch(mode.path("lastResult"), "[A-Z0-9_]{1,80}")
                    || !integer(mode.path("ageMs"), 0, 60000, false))) throw invalid();
            if (!mode.isNull()) {
                var seen = new java.util.HashSet<String>();
                for (var map : maps) if (!map.isTextual() || !map.asText().matches(MAP_STEM) || !seen.add(map.asText())) throw invalid();
            }
        }
        if (n.has("host")) {
            var host = n.path("host");
            // Display only: Pi hostname, board serial, CPU and memory. Older Robots omit the key.
            if (!host.isObject() || !host.propertyNames().equals(HOST)
                    || !integer(host.path("ageMs"), 0, 60000, false)
                    || !nullableMatch(host.path("hostname"), HOSTNAME)
                    || !nullableMatch(host.path("model"), HOST_MODEL)
                    || !nullableMatch(host.path("serial"), HOST_SERIAL)
                    || !integer(host.path("cpuCount"), 1, 16, true)
                    || !number(host.path("cpuPercent"), 0, 100, true)
                    || !number(host.path("cpuTempC"), -20, 120, true)
                    || !number(host.path("memoryPercent"), 0, 100, true)
                    || !integer(host.path("uptimeSeconds"), 0, 315_360_000, true)) throw invalid();
        }
        if (n.has("teleop")) {
            // The ceilings the Robot's Gateway will actually admit. Display and slider bounds only: the
            // Gateway stays the enforcer, and 0 is a Robot that refuses Teleop rather than a missing value.
            var teleop = n.path("teleop");
            if (!teleop.isObject() || !teleop.propertyNames().equals(TELEOP_CAPS)
                    || !number(teleop.path("maxLinearSpeed"), 0, 0.5, false)
                    || !number(teleop.path("maxAngularSpeed"), 0, 0.8, false)) throw invalid();
        }
        if (n.has("plan")) {
            var plan = n.path("plan"); var points = plan.path("points");
            if (!plan.isObject() || !plan.propertyNames().equals(Set.of("frameId","ageMs","points"))
                    || !"map".equals(plan.path("frameId").asText())
                    || !plan.path("ageMs").isIntegralNumber() || plan.path("ageMs").asLong() < 0 || plan.path("ageMs").asLong() > 60000
                    || !points.isArray() || points.size() < 2 || points.size() > PLAN_MAX_POINTS) throw invalid();
            for (var point : points)
                if (!point.isArray() || point.size() != 2 || !bounded(point.path(0), 1000) || !bounded(point.path(1), 1000)) throw invalid();
        }
        return n;
    }
    /** OPERATION on {prefix}/operations: QoS 1, not retained, the Robot never executes it after expiresAt. */
    public String operation(String requestId, String operation, java.time.Instant sentAt, java.time.Instant expiresAt, JsonNode params) {
        var n = json.createObjectNode().put("schemaVersion", 2).put("type", "OPERATION").put("robotId", ROBOT)
                .put("requestId", requestId).put("operation", operation)
                .put("sentAt", sentAt.toString()).put("expiresAt", expiresAt.toString());
        n.set("params", params);
        return n.toString();
    }
    /** OPERATION_ACK from {prefix}/operation-acks; the caller matches requestId and operation to its own request. */
    public JsonNode operationAck(byte[] payload) {
        var n = strict(payload);
        var fields = new java.util.HashSet<>(n.propertyNames());
        fields.remove("result");
        if (!n.isObject() || !fields.equals(OPERATION_ACK)
                || !n.path("schemaVersion").isIntegralNumber() || !n.path("schemaVersion").canConvertToInt() || n.path("schemaVersion").asInt() != 2
                || !"OPERATION_ACK".equals(n.path("type").asText()) || !n.path("type").isTextual()
                || !ROBOT.equals(n.path("robotId").asText()) || !n.path("robotId").isTextual()
                || !n.path("requestId").isTextual() || !n.path("requestId").asText().matches(REQUEST_ID)
                || !text(n.path("operation"), OPERATIONS) || !n.path("accepted").isBoolean()
                || !n.path("status").isTextual() || !n.path("status").asText().matches("[A-Z0-9_]{1,80}")
                || !n.path("observedAt").isTextual()) throw invalid();
        try { java.time.Instant.parse(n.path("observedAt").asText()); } catch (Exception e) { throw invalid(); }
        boolean alertResult = "ALERT_LOCATION_RESOLVED".equals(n.path("status").asText());
        if (alertResult != n.has("result")) throw invalid();
        if (alertResult) {
            var result = n.path("result");
            if (!"AUTO_LOCALIZE".equals(n.path("operation").asText()) || !n.path("accepted").asBoolean()
                    || !result.isObject()
                    || !result.propertyNames().equals(Set.of("mapKey","mapSha256","x","y","yaw","source","localizedAt"))
                    || !result.path("mapKey").isTextual() || !result.path("mapKey").asText().matches(MAP_STEM)
                    || !result.path("mapSha256").isTextual() || !result.path("mapSha256").asText().matches(SHA256)
                    || !number(result.path("x"), -1000, 1000, false)
                    || !number(result.path("y"), -1000, 1000, false)
                    || !number(result.path("yaw"), -Math.PI, Math.PI, false)
                    || !text(result.path("source"), Set.of("AMCL","SCAN_MATCHING"))
                    || !result.path("localizedAt").isTextual()) throw invalid();
            try { java.time.Instant.parse(result.path("localizedAt").asText()); } catch (Exception e) { throw invalid(); }
        }
        return n;
    }
    private static boolean text(JsonNode v, Set<String> allowed) {
        return v.isTextual() && allowed.contains(v.asText());
    }
    private static boolean positiveLong(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToLong() && value.asLong() > 0;
    }

    private static boolean localizationFields(java.util.Collection<String> names) {
        var fields = new java.util.HashSet<>(names);
        fields.remove("missionId");
        return fields.equals(LOCALIZATION);
    }

    private static boolean nullableText(JsonNode v, Set<String> allowed) {
        return v.isNull() || text(v, allowed);
    }
    /** activeMapSha256 / driveMode are optional so an older Robot's mode stays valid. */
    private static boolean modeFields(java.util.Collection<String> names) {
        var rest = new java.util.HashSet<>(names);
        rest.remove("activeMapSha256");
        rest.remove("driveMode");
        return rest.equals(MODE);
    }
    /** Exactly the required envelope, plus any subset of the optional keys a newer Robot may add. */
    private static boolean telemetryFields(java.util.Collection<String> names) {
        if (!names.containsAll(TELEMETRY)) return false;
        for (String name : names) if (!TELEMETRY.contains(name) && !TELEMETRY_OPTIONAL.contains(name)) return false;
        return true;
    }
    private static boolean bounded(JsonNode value, double limit) {
        return value.isNumber() && Double.isFinite(value.asDouble()) && Math.abs(value.asDouble()) <= limit;
    }
    public static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "MQTT_PAYLOAD_INVALID", "MQTT payload không đúng contract v2.");
    }
}
