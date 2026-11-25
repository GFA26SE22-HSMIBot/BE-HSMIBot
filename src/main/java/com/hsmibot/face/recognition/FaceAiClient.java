package com.hsmibot.face.recognition;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.net.http.HttpClient;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.*;

/**
 * Internal client of the AI Face service: SCRFD detection, alignment and configured ArcFace embeddings. The service holds no
 * gallery and makes no identity decision; matching happens here.
 */
@Component
public class FaceAiClient {
    public static final int MAX_IMAGE_BYTES = 8_388_608;
    public static final int EMBEDDING_SIZE = 512;
    public record Face(List<Integer> bbox, double score, boolean usable, double quality, List<String> reasons, float[] embedding) {}
    public record Analysis(String fingerprint, int width, int height, List<Face> faces) {}
    /**
     * One enrollment vector per submitted photo (1 or 5) for the model fingerprint.
     * A null entry means that slot had no usable face (NO_FACE) — never a seeded fake vector.
     */
    public record Enrollment(String fingerprint, List<float[]> embeddings) {}
    /** A registration photo failed a published rule. The message is safe to show. */
    public static class RejectedException extends RuntimeException {
        private final String code;
        private final int slot;
        public RejectedException(String code, int slot, String message) {
            super(message);
            this.code = code;
            this.slot = slot;
        }
        public String code() { return code; }
        public int slot() { return slot; }
    }
    private static final java.util.Set<String> ENROLLMENT_CODES = java.util.Set.of(
            "FACE_ENROLLMENT_COUNT", "FACE_IMAGE_INVALID", "FACE_COUNT_INVALID", "FACE_DET_SCORE_LOW",
            "FACE_TOO_SMALL", "FACE_BLURRY", "FACE_TOO_DARK", "FACE_OVEREXPOSED", "FACE_LANDMARKS_INVALID", "FACE_NOT_FRONTAL",
            "FACE_ANGLE_MISSING", "FACE_ANGLE_TOO_SMALL", "FACE_ANGLE_TOO_LARGE", "FACE_ANGLE_WRONG_SIDE",
            "FACE_IDENTITY_MISMATCH", "FACE_DUPLICATE", "FACE_EMBEDDING_INVALID");
    /** The service is not configured, unreachable or answered outside its contract; never an identity result. */
    public static class UnavailableException extends RuntimeException {
        public UnavailableException(String code) { super(code); }
    }
    private final String baseUrl;
    private final String token;
    private final JsonMapper json;
    private final RestClient client;

    /** Backward-compatible constructor used by unit tests and non-Spring callers. */
    public FaceAiClient(String baseUrl, int connectMs, int readMs, JsonMapper json) {
        this(baseUrl, "", connectMs, readMs, json);
    }

    @Autowired
    public FaceAiClient(@Value("${app.face.ai.url:}") String baseUrl,
                        @Value("${app.face.ai.token:}") String token,
                        @Value("${app.face.ai.connect-timeout-ms:2000}") int connectMs,
                        @Value("${app.face.ai.read-timeout-ms:20000}") int readMs, JsonMapper json) {
        var url = baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
        if (!url.isEmpty() && !url.matches("https?://[A-Za-z0-9.-]+(:[0-9]{1,5})?"))
            throw new IllegalStateException("FACE_AI_URL must be an http(s) origin without path or credentials");
        this.baseUrl = url;
        this.token = token == null ? "" : token.trim();
        this.json = json;
        // The default HTTP/2 client sends an h2c upgrade over http://, which uvicorn answers with 500.
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(connectMs)).build());
        factory.setReadTimeout(Duration.ofMillis(readMs));
        this.client = RestClient.builder().requestFactory(factory).build();
        var enrollFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(connectMs)).build());
        enrollFactory.setReadTimeout(Duration.ofMillis(Math.max(readMs, 60_000)));
        this.enrollClient = RestClient.builder().requestFactory(enrollFactory).build();
    }
    private final RestClient enrollClient;

    public boolean configured() { return !baseUrl.isEmpty(); }

    public Analysis analyze(byte[] image, String contentType) {
        if (!configured()) throw new UnavailableException("AI_NOT_CONFIGURED");
        if (image == null || image.length == 0 || image.length > MAX_IMAGE_BYTES) throw new UnavailableException("EVIDENCE_UNREADABLE");
        byte[] body;
        try {
            var request = client.post().uri(baseUrl + "/v1/faces/analyze")
                    .contentType(MediaType.parseMediaType(contentType));
            if (!token.isEmpty()) request.header("Authorization", "Bearer " + token);
            body = request.body(image).retrieve().body(byte[].class);
        } catch (RuntimeException e) {
            throw new UnavailableException("AI_UNAVAILABLE");
        }
        return parse(body);
    }

    /** Fingerprint of the model the service has loaded, without running an inference. */
    public String modelFingerprint() {
        if (!configured()) throw new UnavailableException("AI_NOT_CONFIGURED");
        byte[] body;
        try {
            var request = client.get().uri(baseUrl + "/internal/v1/models").accept(MediaType.APPLICATION_JSON);
            if (!token.isEmpty()) request.header("Authorization", "Bearer " + token);
            body = request.retrieve().body(byte[].class);
        } catch (RuntimeException e) {
            throw new UnavailableException("AI_UNAVAILABLE");
        }
        try {
            var model = json.readTree(body).path("models").path(0);
            var fingerprint = model.path("fingerprint").asText("");
            if (!model.path("loaded").asBoolean(false) || !fingerprint.matches("[0-9a-f]{16,64}"))
                throw new IllegalArgumentException();
            return fingerprint;
        } catch (RuntimeException e) {
            throw new UnavailableException("AI_UNAVAILABLE");
        }
    }

    /**
     * JPEG/PNG payloads already normalized by storage: three for a visitor, five for a household member.
     * Identity rules run in the AI service, which answers with one vector per photo.
     */
    public Enrollment enroll(List<byte[]> images) {
        if (!configured()) throw new UnavailableException("AI_NOT_CONFIGURED");
        if (images == null || !validSetSize(images.size()) || images.stream()
                .anyMatch(image -> image == null || image.length == 0 || image.length > MAX_IMAGE_BYTES)) {
            throw new RejectedException("FACE_ENROLLMENT_COUNT", 0,
                    "Cần đúng 3 ảnh (visitor) hoặc 5 ảnh (thành viên) hợp lệ.");
        }
        var root = json.createObjectNode();
        var array = root.putArray("images");
        for (byte[] image : images) array.add(Base64.getEncoder().encodeToString(image));
        byte[] payload;
        try {
            payload = json.writeValueAsBytes(root);
        } catch (RuntimeException e) {
            throw new UnavailableException("AI_UNAVAILABLE");
        }
        int status;
        byte[] body;
        try {
            var exchanged = enrollClient.post().uri(baseUrl + "/v1/faces/enroll")
                    .contentType(MediaType.APPLICATION_JSON);
            if (!token.isEmpty()) exchanged.header("Authorization", "Bearer " + token);
            var response = exchanged.body(payload).exchange((request, clientResponse) -> {
                var bytes = clientResponse.getBody().readNBytes(8_000_000);
                return Map.entry(clientResponse.getStatusCode().value(), bytes);
            });
            status = response.getKey();
            body = response.getValue();
        } catch (RuntimeException e) {
            throw new UnavailableException("AI_UNAVAILABLE");
        }
        return parseEnrollment(status, body);
    }

    Enrollment parseEnrollment(int status, byte[] body) {
        try {
            var node = json.readTree(body);
            if (node.path("ok").asBoolean(false) && status == 200) {
                var fingerprint = node.path("model").path("fingerprint").asText("");
                var encoded = node.path("embeddings");
                if (!fingerprint.matches("[0-9a-f]{16,64}") || !encoded.isArray() || !validSetSize(encoded.size()))
                    throw new IllegalArgumentException();
                var vectors = new ArrayList<float[]>();
                for (var item : encoded) {
                    if (item == null || item.isNull() || item.isMissingNode()) {
                        vectors.add(null);
                        continue;
                    }
                    var text = item.asText("");
                    if (text == null || text.isBlank()) {
                        vectors.add(null);
                        continue;
                    }
                    vectors.add(decode(Base64.getDecoder().decode(text)));
                }
                // List.copyOf rejects nulls; null slots mean NO_FACE.
                return new Enrollment(fingerprint, Collections.unmodifiableList(vectors));
            }
            var code = node.path("code").asText("");
            var message = node.path("message").asText("");
            int slot = node.path("slot").asInt(-1);
            if ((status == 400 || status == 200) && ENROLLMENT_CODES.contains(code) && slot >= 0 && slot <= 5 && safeText(message))
                throw new RejectedException(code, slot, message);
        } catch (RejectedException rejected) {
            throw rejected;
        } catch (RuntimeException e) {
            throw new UnavailableException("AI_UNAVAILABLE");
        }
        throw new UnavailableException("AI_UNAVAILABLE");
    }
    /** A visitor is enrolled from three photos (front/left/right); a member from five. */
    public static boolean validSetSize(int count) { return count == 3 || count == 5; }
    private static boolean safeText(String message) {
        return message != null && message.length() >= 8 && message.length() <= 200 && message.chars().allMatch(ch -> ch >= 0x20);
    }

    Analysis parse(byte[] body) {
        try {
            var n = json.readTree(body);
            var fingerprint = n.path("model").path("fingerprint").asText("");
            if (!fingerprint.matches("[0-9a-f]{16,64}") || !n.path("faces").isArray() || n.path("faces").size() > 100)
                throw new IllegalArgumentException();
            var faces = new ArrayList<Face>();
            for (var f : n.path("faces")) {
                var bbox = new ArrayList<Integer>();
                for (var v : f.path("bbox")) bbox.add(v.asInt());
                var q = f.path("quality");
                if (bbox.size() != 4 || !unit(f.path("det_score")) || !q.path("passed").isBoolean() || !unit(q.path("score")))
                    throw new IllegalArgumentException();
                var reasons = new ArrayList<String>();
                q.path("reasons").forEach(r -> reasons.add(r.asText()));
                var vector = vector(f.path("embedding"));
                // An embedding is only meaningful for a face the service judged usable.
                faces.add(new Face(List.copyOf(bbox), f.path("det_score").asDouble(), q.path("passed").asBoolean() && vector != null,
                        q.path("score").asDouble(), List.copyOf(reasons), vector));
            }
            return new Analysis(fingerprint, n.path("image").path("width").asInt(), n.path("image").path("height").asInt(), List.copyOf(faces));
        } catch (RuntimeException e) {
            throw new UnavailableException("AI_UNAVAILABLE");
        }
    }
    private static boolean unit(JsonNode v) { return v.isNumber() && Double.isFinite(v.asDouble()) && v.asDouble() >= 0 && v.asDouble() <= 1; }
    private static float[] vector(JsonNode v) {
        if (v.isNull() || v.isMissingNode()) return null;
        return decode(Base64.getDecoder().decode(v.asText()));
    }
    /** Little-endian float32 bytes to an L2-normalized vector; rejects anything that is not 512 finite values. */
    public static float[] decode(byte[] raw) {
        if (raw == null || raw.length != EMBEDDING_SIZE * 4) throw new IllegalArgumentException("Invalid embedding size");
        var buffer = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        var out = new float[EMBEDDING_SIZE];
        double norm = 0;
        for (int i = 0; i < out.length; i++) {
            out[i] = buffer.getFloat();
            if (!Float.isFinite(out[i])) throw new IllegalArgumentException("Invalid embedding value");
            norm += out[i] * (double) out[i];
        }
        if (norm < 1e-12) throw new IllegalArgumentException("Zero embedding");
        double scale = 1 / Math.sqrt(norm);
        for (int i = 0; i < out.length; i++) out[i] = (float) (out[i] * scale);
        return out;
    }
    public static byte[] encode(float[] vector) {
        var buffer = ByteBuffer.allocate(vector.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float v : vector) buffer.putFloat(v);
        return buffer.array();
    }
}
