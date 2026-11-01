package com.hsmibot.robot.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.service.HousePolicyService;
import com.hsmibot.robot.repository.RobotRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Live MJPEG relay from the robot camera to authorized browsers. All viewers share one upstream
 * connection, opened by the first viewer and closed when the last one leaves. Each viewer keeps only
 * the newest frame, so a slow browser skips frames instead of growing a buffer. Nothing is stored.
 */
@Service
public class RobotCameraRelay {
    public static final String BOUNDARY = "hsmibotframe";
    private static final Logger log = LoggerFactory.getLogger(RobotCameraRelay.class);
    private final RobotCameraSettings settings;
    private final RobotRepository robots;
    private final HousePolicyService policy;
    private final Object lock = new Object();
    private final Set<Viewer> viewers = new HashSet<>();
    private Upstream upstream;

    public RobotCameraRelay(RobotCameraSettings settings, RobotRepository robots, HousePolicyService policy) {
        this.settings = settings; this.robots = robots; this.policy = policy;
        if (!settings.getStreamUrl().isBlank()) source(settings.getStreamUrl());
    }

    /** One browser's view of the stream; close it when the HTTP response ends. */
    public final class Viewer implements AutoCloseable {
        private byte[] latest;
        private boolean ended;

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

        @Override public void close() { release(this); }
    }

    /** Checks House LIVE_VIEW (OWNER always; MEMBER by House policy) and joins the shared stream. */
    @Transactional(readOnly = true)
    public Viewer open(Long accountId, Long robotId) {
        var robot = robots.findById(robotId).filter(r -> r.getHouse() != null)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ROBOT_NOT_FOUND", "Không tìm thấy robot."));
        policy.require(accountId, robot.getHouse().getHouseId(), HousePolicyService.Permission.LIVE_VIEW);
        if (!settings.serves(robotId))
            throw new ApiException(HttpStatus.NOT_FOUND, "CAMERA_NOT_CONFIGURED", "Robot chưa được cấu hình camera trực tiếp.");
        synchronized (lock) {
            if (viewers.size() >= settings.getMaxViewers())
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "CAMERA_BUSY", "Đã đạt số người xem camera tối đa.");
            var viewer = new Viewer();
            viewers.add(viewer);
            if (upstream == null) {
                upstream = new Upstream(source(settings.getStreamUrl()));
                Thread.ofPlatform().daemon().name("hsmibot-camera-relay").start(upstream);
            }
            return viewer;
        }
    }

    int viewerCount() { synchronized (lock) { return viewers.size(); } }
    boolean upstreamActive() { synchronized (lock) { return upstream != null; } }

    private void release(Viewer viewer) {
        synchronized (lock) {
            viewers.remove(viewer);
            if (viewers.isEmpty() && upstream != null) {
                upstream.stop();
                upstream = null;
            }
        }
    }

    private void broadcast(Upstream source, byte[] frame) {
        synchronized (lock) {
            if (upstream != source) return;
            viewers.forEach(v -> v.offer(frame));
        }
    }

    private void finish(Upstream source) {
        synchronized (lock) {
            if (upstream != source) return;
            upstream = null;
            viewers.forEach(Viewer::end);
            viewers.clear();
        }
    }

    @PreDestroy
    void shutdown() {
        synchronized (lock) {
            if (upstream != null) upstream.stop();
            upstream = null;
            viewers.forEach(Viewer::end);
            viewers.clear();
        }
    }

    private static URI source(String url) {
        var uri = URI.create(url.trim());
        if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) || uri.getHost() == null || uri.getUserInfo() != null)
            throw new IllegalArgumentException("app.robot.camera.stream-url must be an http(s) URL with a host and no credentials");
        return uri;
    }

    private final class Upstream implements Runnable {
        private final URI uri;
        private volatile boolean stopped;
        private volatile HttpURLConnection connection;

        Upstream(URI uri) { this.uri = uri; }

        void stop() {
            stopped = true;
            var c = connection;
            if (c != null) c.disconnect(); // unblocks the reader thread's socket read
        }

        @Override public void run() {
            HttpURLConnection c = null;
            try {
                // Fixed configured URL: no proxy, no redirects, no keep-alive reuse.
                c = (HttpURLConnection) uri.toURL().openConnection(Proxy.NO_PROXY);
                connection = c;
                if (stopped) return;
                c.setInstanceFollowRedirects(false);
                c.setUseCaches(false);
                c.setConnectTimeout((int) settings.getConnectTimeout().toMillis());
                c.setReadTimeout((int) settings.getFrameTimeout().toMillis());
                c.setRequestProperty("Accept", "multipart/x-mixed-replace");
                c.setRequestProperty("Connection", "close");
                if (c.getResponseCode() != 200) throw new IOException("camera returned HTTP " + c.getResponseCode());
                String boundary = MjpegReader.boundary(c.getContentType());
                if (boundary == null) throw new IOException("camera did not return multipart/x-mixed-replace");
                var reader = new MjpegReader(new BufferedInputStream(c.getInputStream()), boundary, settings.getMaxFrameBytes());
                for (byte[] frame; !stopped && (frame = reader.next()) != null; ) broadcast(this, frame);
            } catch (IOException | RuntimeException e) {
                if (!stopped) log.warn("Robot camera stream ended: {}", e.getMessage());
            } finally {
                if (c != null) c.disconnect();
                finish(this);
            }
        }
    }
}
