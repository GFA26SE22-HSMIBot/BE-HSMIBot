package com.hsmibot.robot.service;

import jakarta.annotation.PostConstruct;
import lombok.Getter;
import lombok.Setter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The robot camera's MJPEG source comes only from server configuration (never from a request), so
 * clients cannot make the Backend fetch an arbitrary URL (SSRF). An empty URL disables live view.
 *
 * <p>Resolution order for a robot id: {@link #robotBaseUrls} entry, then the explicit legacy
 * {@link #streamUrl} (single robot), then {@link #baseUrl} joined with {@link #streamPath}.
 * {@link #robotDatabaseId} limits the single-robot settings to one database id; leave it blank to
 * let the global URL apply to every robot that has no explicit entry.</p>
 */
@Component
@ConfigurationProperties("app.robot.camera")
@Getter @Setter
public class RobotCameraSettings {
    private static final Logger log = LoggerFactory.getLogger(RobotCameraSettings.class);
    /** Header the Robot camera service expects; the value is never logged or exposed. */
    public static final String SHARED_SECRET_HEADER = "X-Robot-Camera-Key";

    /** Master switch; false makes every camera API answer CAMERA_DISABLED. */
    private boolean enabled = true;
    /**
     * Legacy single-robot MJPEG URL over the tailnet, e.g. http://<pi-tailscale-ip>:8081/stream.
     * Empty and no base-url means live view is not configured.
     */
    private String streamUrl = "";
    /** Robot camera service origin, e.g. http://<pi-tailscale-ip>:8081. */
    private String baseUrl = "";
    /** Appended to {@link #baseUrl} to build the MJPEG endpoint; the Robot serves GET /stream. */
    private String streamPath = "/stream";
    /** Appended to {@link #baseUrl} to build the health endpoint; the Robot serves GET /health. */
    private String healthPath = "/health";
    /** Optional per-robot base URL override; keys are robot database ids. */
    private Map<Long, String> robotBaseUrls = new LinkedHashMap<>();
    /** Database ID of the robot that owns the single-robot settings; blank means "any robot". */
    private Long robotDatabaseId;
    private Duration connectTimeout = Duration.ofSeconds(5);
    /** Upstream socket read timeout; a silent camera is detected per frame by {@link #frameTimeout}. */
    private Duration readTimeout = Duration.ofSeconds(30);
    /** Per-frame wait for a viewer; a silent camera ends the stream instead of hanging. */
    private Duration frameTimeout = Duration.ofSeconds(5);
    /** Bound for the non-streaming health probe of the status API. */
    private Duration healthTimeout = Duration.ofSeconds(2);
    /** Viewers reconnect after this, re-checking JWT and House policy. */
    private Duration maxSession = Duration.ofMinutes(10);
    /** Concurrent viewers served by the single shared upstream connection. */
    private int maxViewers = 3;
    private int maxFrameBytes = 2 * 1024 * 1024;
    /** Shared secret sent to the Robot camera service; blank sends no header (Tailscale ACL only). */
    private String sharedSecret = "";
    /** When true, a blank {@link #sharedSecret} fails startup instead of silently calling the Robot unauthenticated. */
    private boolean requireSharedSecret = false;

    /** Alias for {@link #maxViewers} to support max-concurrent-streams configuration property. */
    public int getMaxConcurrentStreams() { return maxViewers; }
    public void setMaxConcurrentStreams(int n) { this.maxViewers = n; }

    /** True when this Backend may serve the live camera of that robot database id. */
    public boolean serves(Long robotId) {
        return enabled && robotId != null && !resolveStreamUrl(robotId).isBlank();
    }

    /** Fully resolved upstream MJPEG URL for a robot, or "" when live view is not configured. */
    public String resolveStreamUrl(Long robotId) {
        String explicit = robotId == null ? null : robotBaseUrls.get(robotId);
        if (explicit != null && !explicit.isBlank()) return join(explicit, streamPath);
        if (robotDatabaseId != null && !robotDatabaseId.equals(robotId)) return "";
        if (streamUrl != null && !streamUrl.isBlank()) return streamUrl.trim();
        return baseUrl == null || baseUrl.isBlank() ? "" : join(baseUrl, streamPath);
    }

    /**
     * Fully resolved upstream health URL for a robot, or "" when the camera is not configured.
     * When only {@link #streamUrl} is set, the health endpoint is its own origin plus
     * {@link #healthPath}, so one configured URL covers both Robot endpoints.
     */
    public String resolveHealthUrl(Long robotId) {
        String explicit = robotId == null ? null : robotBaseUrls.get(robotId);
        if (explicit != null && !explicit.isBlank()) return join(explicit, healthPath);
        if (robotDatabaseId != null && !robotDatabaseId.equals(robotId)) return "";
        if (streamUrl != null && !streamUrl.isBlank()) {
            var uri = URI.create(streamUrl.trim());
            if (uri.getHost() != null)
                return join(uri.getScheme() + "://" + uri.getRawAuthority(), healthPath);
        }
        return baseUrl == null || baseUrl.isBlank() ? "" : join(baseUrl, healthPath);
    }

    private static String join(String origin, String path) {
        String trimmedOrigin = origin.trim();
        while (trimmedOrigin.endsWith("/")) trimmedOrigin = trimmedOrigin.substring(0, trimmedOrigin.length() - 1);
        String trimmedPath = path == null ? "" : path.trim();
        if (trimmedPath.isEmpty()) return trimmedOrigin;
        return trimmedOrigin + (trimmedPath.startsWith("/") ? trimmedPath : "/" + trimmedPath);
    }

    /**
     * Validates every configured URL and the resource limits; called at startup so a typo stops the
     * application instead of failing on the first viewer. Throws IllegalArgumentException, which the
     * relay test constructs directly.
     */
    public void assertValid() {
        validateUrl(streamUrl, "app.robot.camera.stream-url");
        validateUrl(baseUrl, "app.robot.camera.base-url");
        robotBaseUrls.forEach((robotId, url) -> validateUrl(url, "app.robot.camera.robot-base-urls[" + robotId + "]"));
        positive(connectTimeout, "app.robot.camera.connect-timeout");
        positive(readTimeout, "app.robot.camera.read-timeout");
        positive(frameTimeout, "app.robot.camera.frame-timeout");
        positive(healthTimeout, "app.robot.camera.health-timeout");
        positive(maxSession, "app.robot.camera.max-session");
        if (maxViewers < 1) throw new IllegalArgumentException("app.robot.camera.max-viewers must be at least 1");
        if (maxFrameBytes < 1024) throw new IllegalArgumentException("app.robot.camera.max-frame-bytes must be at least 1024");
        if (requireSharedSecret && (sharedSecret == null || sharedSecret.isBlank()))
            throw new IllegalArgumentException("app.robot.camera.require-shared-secret is true but app.robot.camera.shared-secret is empty");
        if (sharedSecret != null && !sharedSecret.isBlank() && sharedSecret.length() < 16)
            throw new IllegalArgumentException("app.robot.camera.shared-secret must be at least 16 characters");
    }

    @PostConstruct
    void validate() {
        assertValid();
        if (sharedSecret == null || sharedSecret.isBlank())
            log.warn("Robot camera shared secret is not configured; upstream calls carry no {} header. "
                    + "Rely on the Tailscale ACL or set ROBOT_CAMERA_SHARED_SECRET.", SHARED_SECRET_HEADER);
    }

    private static void validateUrl(String value, String property) {
        if (value == null || value.isBlank()) return;
        final URI uri;
        try {
            uri = URI.create(value.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(property + " is not a valid URL: " + e.getMessage(), e);
        }
        boolean http = "http".equals(uri.getScheme()) || "https".equals(uri.getScheme());
        if (!http || uri.getHost() == null || uri.getUserInfo() != null)
            throw new IllegalArgumentException(property + " must be an http(s) URL with a host and no credentials");
    }

    private static void positive(Duration value, String property) {
        if (value == null || value.isZero() || value.isNegative())
            throw new IllegalArgumentException(property + " must be a positive duration");
    }
}
