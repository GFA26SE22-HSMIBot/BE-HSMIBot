package com.hsmibot.robot.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.service.HousePolicyService;
import com.hsmibot.robot.repository.RobotRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.NoRouteToHostException;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Live MJPEG relay from the robot camera to authorized browsers. All viewers of one robot share a
 * single upstream connection, opened by the first viewer and closed when the last one leaves: the Pi
 * keeps one camera pipeline, the Backend never opens a capture per viewer. Each viewer keeps only the
 * newest frame, so a slow browser skips frames instead of growing an unbounded buffer. Nothing is
 * stored, nothing goes through MQTT, and no Media record is created.
 */
@Service
public class RobotCameraRelay {
    /** Boundary the Backend emits downstream; the upstream boundary is parsed, never echoed blindly. */
    public static final String BOUNDARY = "hsmibotframe";
    private static final Logger log = LoggerFactory.getLogger(RobotCameraRelay.class);

    /** Why an upstream connection ended; mapped to the API error contract before the body is committed. */
    public enum FailureKind { CONNECT_TIMEOUT, UNREACHABLE, SILENT, STREAM_ENDED, UNAUTHORIZED, UNAVAILABLE, INVALID_RESPONSE }

    /** Upstream failure with a message that never contains the URL, the secret or a token. */
    public record UpstreamFailure(FailureKind kind, String detail) {
        static UpstreamFailure of(FailureKind kind, String detail) { return new UpstreamFailure(kind, detail); }

        public ApiException toApiException() {
            return switch (kind) {
                case CONNECT_TIMEOUT -> new ApiException(HttpStatus.GATEWAY_TIMEOUT, "CAMERA_TIMEOUT",
                        "Robot camera không phản hồi kịp thời gian chờ kết nối.");
                case UNAUTHORIZED -> new ApiException(HttpStatus.BAD_GATEWAY, "CAMERA_UPSTREAM_UNAUTHORIZED",
                        "Robot camera từ chối xác thực của Backend.");
                case INVALID_RESPONSE -> new ApiException(HttpStatus.BAD_GATEWAY, "CAMERA_INVALID_RESPONSE",
                        "Robot camera trả về dữ liệu không phải MJPEG hợp lệ.");
                case UNREACHABLE, SILENT, STREAM_ENDED, UNAVAILABLE -> new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                        "CAMERA_UNAVAILABLE", "Không nhận được hình ảnh từ camera robot.");
            };
        }
    }

    /** Observable state of one robot's relay, used by the status API without touching the camera. */
    public record LiveState(boolean upstreamActive, int viewers, Long lastFrameAgeMs) {}

    private final RobotCameraSettings settings;
    private final RobotCameraAccess access;
    private final Object lock = new Object();
    private final Map<Long, Upstream> upstreams = new HashMap<>();
    private final Map<Long, Set<Viewer>> viewersByRobot = new HashMap<>();

    @Autowired
    public RobotCameraRelay(RobotCameraSettings settings, RobotCameraAccess access) {
        this.settings = settings;
        this.access = access;
        settings.assertValid(); // a bad configured URL stops startup, not the first viewer
    }

    /** Compatibility constructor for tests that instantiate (settings, robots, policy). */
    public RobotCameraRelay(RobotCameraSettings settings, RobotRepository robots, HousePolicyService policy) {
        this(settings, new RobotCameraAccess(robots, policy, settings));
    }

    /** Exposes the access gate for the status endpoint. */
    public RobotCameraAccess getAccess() { return access; }

    /** One browser's view of the stream; close it when the HTTP response ends. */
    public final class Viewer implements AutoCloseable {
        private final Long robotId;
        private final Upstream upstream;
        private byte[] latest;
        private boolean ended;

        private Viewer(Long robotId, Upstream upstream) { this.robotId = robotId; this.upstream = upstream; }

        private synchronized void offer(byte[] frame) { latest = frame; notifyAll(); }
        private synchronized void end() { ended = true; notifyAll(); }

        /** Newest frame since the last call, or null when the upstream ended or stayed silent. */
        public synchronized byte[] next(Duration timeout) throws InterruptedException {
            long deadline = System.nanoTime() + timeout.toNanos();
            while (latest == null && !ended) {
                long left = deadline - System.nanoTime();
                if (left <= 0) return null;
                TimeUnit.NANOSECONDS.timedWait(this, left);
            }
            var frame = latest;
            latest = null;
            return frame;
        }

        /** Why the upstream stopped, or null when it is still running. */
        public UpstreamFailure failure() { return upstream.failure; }

        @Override public void close() { release(this); }
    }

    /** Checks House LIVE_VIEW and the configured upstream, then joins the shared stream. */
    public Viewer open(Long accountId, Long robotId) {
        access.requireViewable(accountId, robotId);
        String url = settings.resolveStreamUrl(robotId);
        synchronized (lock) {
            var viewers = viewersByRobot.computeIfAbsent(robotId, key -> new HashSet<>());
            if (viewers.size() >= settings.getMaxViewers())
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "CAMERA_BUSY", "Đã đạt số người xem camera tối đa.");
            var upstream = upstreams.get(robotId);
            if (upstream == null) {
                upstream = new Upstream(robotId, source(url));
                upstreams.put(robotId, upstream);
                // One daemon reader per robot; it exits when the last viewer leaves or the camera stops.
                Thread.ofPlatform().daemon().name("hsmibot-camera-relay-" + robotId).start(upstream);
            }
            var viewer = new Viewer(robotId, upstream);
            viewers.add(viewer);
            return viewer;
        }
    }

    /** State of the relay for one robot; never connects to the camera. */
    public LiveState liveState(Long robotId) {
        synchronized (lock) {
            var upstream = upstreams.get(robotId);
            var viewers = viewersByRobot.get(robotId);
            Long ageMs = upstream == null || upstream.lastFrameAt == 0 ? null
                    : Duration.ofNanos(System.nanoTime() - upstream.lastFrameAt).toMillis();
            return new LiveState(upstream != null, viewers == null ? 0 : viewers.size(), ageMs);
        }
    }

    /**
     * Bounded probe of the Robot's GET /health endpoint, used by the status API so it never claims
     * the camera is there just because a URL is configured. It opens no stream, blocks for at most
     * connect-timeout + health-timeout, and reports false on any failure instead of throwing.
     */
    public boolean cameraReachable(Long robotId) {
        HttpURLConnection connection = null;
        try {
            // Resolution is inside the try: a malformed configured URL must answer
            // CAMERA_DISCONNECTED, never surface as a 500 from the status endpoint.
            String url = settings.resolveHealthUrl(robotId);
            if (url == null || url.isBlank()) return false;
            connection = (HttpURLConnection) source(url).toURL().openConnection(Proxy.NO_PROXY);
            connection.setRequestMethod("GET");
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout((int) settings.getConnectTimeout().toMillis());
            connection.setReadTimeout((int) settings.getHealthTimeout().toMillis());
            connection.setRequestProperty("Connection", "close");
            applySharedSecret(connection);
            return connection.getResponseCode() == 200;
        } catch (IOException | RuntimeException e) {
            // No URL, host or secret in the log line; the status API answers CAMERA_DISCONNECTED.
            log.debug("Robot {} camera health probe failed: {}", robotId, e.getClass().getSimpleName());
            return false;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    int viewerCount() { synchronized (lock) { return viewersByRobot.values().stream().mapToInt(Set::size).sum(); } }
    int viewerCount(Long robotId) { synchronized (lock) { var v = viewersByRobot.get(robotId); return v == null ? 0 : v.size(); } }
    boolean upstreamActive() { synchronized (lock) { return !upstreams.isEmpty(); } }
    boolean upstreamActive(Long robotId) { synchronized (lock) { return upstreams.containsKey(robotId); } }

    private void release(Viewer viewer) {
        synchronized (lock) {
            var viewers = viewersByRobot.get(viewer.robotId);
            if (viewers != null) {
                viewers.remove(viewer);
                if (viewers.isEmpty()) viewersByRobot.remove(viewer.robotId);
            }
            if (!viewersByRobot.containsKey(viewer.robotId)) {
                var upstream = upstreams.remove(viewer.robotId);
                if (upstream != null) upstream.stop(); // unblocks the reader and closes the socket
            }
        }
    }

    private void broadcast(Upstream source, byte[] frame) {
        synchronized (lock) {
            if (upstreams.get(source.robotId) != source) return;
            var viewers = viewersByRobot.get(source.robotId);
            if (viewers != null) viewers.forEach(viewer -> viewer.offer(frame));
        }
    }

    private void finish(Upstream source) {
        synchronized (lock) {
            if (upstreams.get(source.robotId) == source) upstreams.remove(source.robotId);
            var viewers = viewersByRobot.remove(source.robotId);
            if (viewers != null) viewers.forEach(Viewer::end);
        }
    }

    @PreDestroy
    void shutdown() {
        synchronized (lock) {
            upstreams.values().forEach(Upstream::stop);
            upstreams.clear();
            viewersByRobot.values().forEach(viewers -> viewers.forEach(Viewer::end));
            viewersByRobot.clear();
        }
    }

    private static URI source(String url) {
        var uri = URI.create(url.trim());
        if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) || uri.getHost() == null || uri.getUserInfo() != null)
            throw new IllegalArgumentException("app.robot.camera.stream-url must be an http(s) URL with a host and no credentials");
        return uri;
    }

    /** One shared upstream connection per robot; reads frames and fans them out to that robot's viewers. */
    private final class Upstream implements Runnable {
        private final Long robotId;
        private final URI uri;
        private volatile boolean stopped;
        private volatile HttpURLConnection connection;
        private volatile UpstreamFailure failure;
        private volatile long lastFrameAt;

        Upstream(Long robotId, URI uri) { this.robotId = robotId; this.uri = uri; }

        void stop() {
            stopped = true;
            var current = connection;
            if (current != null) current.disconnect(); // unblocks the reader thread's socket read
        }

        @Override public void run() {
            HttpURLConnection current = null;
            boolean streaming = false;
            try {
                // Fixed configured URL: no proxy, no redirects, no cache, no keep-alive reuse.
                current = (HttpURLConnection) uri.toURL().openConnection(Proxy.NO_PROXY);
                connection = current;
                if (stopped) return;
                current.setInstanceFollowRedirects(false);
                current.setUseCaches(false);
                current.setConnectTimeout((int) settings.getConnectTimeout().toMillis());
                Duration socketTimeout = settings.getFrameTimeout() != null && !settings.getFrameTimeout().isZero()
                        ? settings.getFrameTimeout()
                        : settings.getReadTimeout();
                current.setReadTimeout((int) socketTimeout.toMillis());
                current.setRequestProperty("Accept", "multipart/x-mixed-replace");
                current.setRequestProperty("Connection", "close");
                applySharedSecret(current);
                int status;
                try {
                    status = current.getResponseCode();
                } catch (SocketTimeoutException e) {
                    failure = UpstreamFailure.of(FailureKind.CONNECT_TIMEOUT, "connect timed out");
                    return;
                }
                if (status == 401 || status == 403) {
                    failure = UpstreamFailure.of(FailureKind.UNAUTHORIZED, "camera rejected the Backend key (HTTP " + status + ")");
                    return;
                }
                if (status != 200) {
                    failure = UpstreamFailure.of(FailureKind.UNAVAILABLE, "camera returned HTTP " + status);
                    return;
                }
                String boundary = MjpegReader.boundary(current.getContentType());
                if (boundary == null) {
                    failure = UpstreamFailure.of(FailureKind.INVALID_RESPONSE, "camera did not return multipart/x-mixed-replace with a boundary");
                    return;
                }
                streaming = true;
                var reader = new MjpegReader(new BufferedInputStream(current.getInputStream()), boundary, settings.getMaxFrameBytes());
                for (byte[] frame; !stopped && (frame = reader.next()) != null; ) {
                    lastFrameAt = System.nanoTime();
                    broadcast(this, frame);
                }
                if (!stopped) failure = UpstreamFailure.of(FailureKind.STREAM_ENDED, "camera ended the multipart stream");
            } catch (SocketTimeoutException e) {
                if (!stopped) failure = streaming
                        ? UpstreamFailure.of(FailureKind.SILENT, "camera stopped sending frames")
                        : UpstreamFailure.of(FailureKind.CONNECT_TIMEOUT, "connect timed out");
            } catch (EOFException e) {
                if (!stopped) failure = UpstreamFailure.of(FailureKind.STREAM_ENDED, "camera closed the stream");
            } catch (ConnectException | UnknownHostException | NoRouteToHostException e) {
                if (!stopped) failure = UpstreamFailure.of(FailureKind.UNREACHABLE, "camera host unreachable");
            } catch (IOException e) {
                if (!stopped) failure = UpstreamFailure.of(
                        streaming ? FailureKind.INVALID_RESPONSE : FailureKind.UNREACHABLE, e.getMessage());
            } catch (RuntimeException e) {
                if (!stopped) failure = UpstreamFailure.of(FailureKind.INVALID_RESPONSE, e.getClass().getSimpleName());
            } finally {
                if (current != null) current.disconnect();
                finish(this);
                if (failure != null && !stopped) log.warn("Robot {} camera stream ended: {} ({})", robotId, failure.kind(), failure.detail());
            }
        }

    }

    /** Dedicated header; the value is never logged. Blank secret keeps the current Tailscale-only setup. */
    private void applySharedSecret(HttpURLConnection connection) {
        String secret = settings.getSharedSecret();
        if (secret != null && !secret.isBlank())
            connection.setRequestProperty(RobotCameraSettings.SHARED_SECRET_HEADER, secret.trim());
    }
}
