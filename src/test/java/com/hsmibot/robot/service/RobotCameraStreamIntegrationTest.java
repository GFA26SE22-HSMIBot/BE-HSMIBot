package com.hsmibot.robot.service;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.service.JwtService;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import static org.assertj.core.api.Assertions.*;

/**
 * Offline E2E: a loopback mock MJPEG camera (no robot, Tailscale or ROS) -> Backend relay on a random
 * port -> real HTTP client with a Bearer JWT. H2 only; MQTT and schedulers stay disabled.
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties={"app.robot.mqtt.enabled=false","app.schedule.enabled=false","app.auth.allow-account-header=false"})
@ActiveProfiles("test")
class RobotCameraStreamIntegrationTest {
    static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, 1, 2, 3, (byte) 0xFF, (byte) 0xD9};
    @LocalServerPort int port;
    @Autowired AccountRepository accounts; @Autowired HouseRepository houses; @Autowired HouseMemberRepository members;
    @Autowired HouseAccessPolicyRepository policies; @Autowired RobotRepository robots;
    @Autowired JwtService jwt; @Autowired RobotCameraSettings settings; @Autowired RobotCameraRelay relay;
    @Autowired PlatformTransactionManager manager;
    Long owner, member, outsider, house, robot, otherRobot;
    MockCamera camera;

    /** Serves multipart/x-mixed-replace like the robot's mjpeg_stream.py, counting upstream connections. */
    static final class MockCamera implements AutoCloseable {
        final AtomicInteger connections = new AtomicInteger();
        final CountDownLatch disconnected = new CountDownLatch(1);
        volatile int frames = Integer.MAX_VALUE;
        volatile byte[] frame = JPEG;
        volatile boolean silent;
        final HttpServer server;
        final ExecutorService pool = Executors.newCachedThreadPool();

        MockCamera() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(pool);
            server.createContext("/stream", exchange -> {
                connections.incrementAndGet();
                exchange.getResponseHeaders().add("Content-Type", "multipart/x-mixed-replace; boundary=frame");
                exchange.sendResponseHeaders(200, 0);
                try (var out = exchange.getResponseBody()) {
                    if (silent) Thread.sleep(5000);
                    for (int i = 0; i < frames; i++) {
                        out.write(MjpegReaderTest.part("frame", "image/jpeg", frame));
                        out.flush();
                        Thread.sleep(30);
                    }
                } catch (IOException e) {
                    disconnected.countDown();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            server.start();
        }
        String url() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/stream"; }
        @Override public void close() { server.stop(0); pool.shutdownNow(); }
    }

    record Response(int status, String contentType, String cacheControl, String body) {}

    @BeforeEach void fixture() throws IOException {
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            var o = account("Owner"); owner = o.getAccountId();
            var m = account("Member"); member = m.getAccountId();
            outsider = account("Outsider").getAccountId();
            var h = new House(); h.setOwnerAccount(o); h.setHouseName("Camera house"); h.setStatus("ACTIVE"); house = houses.saveAndFlush(h).getHouseId();
            membership(h, o, MemberRole.OWNER); membership(h, m, MemberRole.MEMBER);
            robot = robot(h); otherRobot = robot(h);
        });
        camera = new MockCamera();
        settings.setStreamUrl(camera.url()); settings.setRobotDatabaseId(robot);
        settings.setConnectTimeout(Duration.ofSeconds(1)); settings.setFrameTimeout(Duration.ofSeconds(1));
        settings.setMaxSession(Duration.ofMinutes(10)); settings.setMaxViewers(4);
    }

    @AfterEach void cleanup() throws InterruptedException {
        await(() -> relay.viewerCount() == 0 && !relay.upstreamActive());
        camera.close();
        settings.setStreamUrl(""); settings.setRobotDatabaseId(null);
    }

    Account account(String name) {
        var a = new Account(); a.setEmail(UUID.randomUUID() + "@example.com"); a.setFullName(name);
        a.setStatus(AccountStatus.ACTIVE); a.setEmailVerifiedAt(Instant.now());
        return accounts.saveAndFlush(a);
    }
    void membership(House h, Account a, MemberRole role) {
        var hm = new HouseMember(); hm.setHouse(h); hm.setAccount(a); hm.setRole(role); hm.setStatus(MemberStatus.ACTIVE); hm.setDisplayName(a.getFullName());
        members.saveAndFlush(hm);
    }
    Long robot(House h) {
        var r = new Robot(); r.setHouse(h); r.setStatus("OFFLINE"); r.setSerialNumber(UUID.randomUUID().toString());
        return robots.saveAndFlush(r).getRobotId();
    }

    HttpURLConnection open(Long accountId, String path) throws IOException {
        var c = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + path).toURL().openConnection();
        if (accountId != null) c.setRequestProperty("Authorization", "Bearer " + jwt.issue(accountId));
        c.setReadTimeout(5000);
        return c;
    }
    HttpURLConnection stream(Long accountId) throws IOException { return open(accountId, "/api/robots/" + robot + "/camera/stream"); }
    static MjpegReader frames(HttpURLConnection c) throws IOException {
        return new MjpegReader(c.getInputStream(), MjpegReader.boundary(c.getContentType()), 1 << 20);
    }
    static Response response(HttpURLConnection c) throws IOException {
        int status = c.getResponseCode();
        InputStream body = status < 400 ? null : c.getErrorStream();
        var text = body == null ? "" : new String(body.readAllBytes(), StandardCharsets.UTF_8);
        c.disconnect();
        return new Response(status, c.getContentType(), c.getHeaderField("Cache-Control"), text);
    }
    static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!condition.getAsBoolean()) { if (System.nanoTime() > deadline) fail("condition not reached"); Thread.sleep(20); }
    }

    @Test void ownerReceivesRelayedFramesAndClosingTheBrowserReleasesUpstream() throws Exception {
        var c = stream(owner);
        assertThat(c.getResponseCode()).isEqualTo(200);
        assertThat(c.getContentType()).isEqualTo("multipart/x-mixed-replace; boundary=" + RobotCameraRelay.BOUNDARY);
        assertThat(c.getHeaderField("Cache-Control")).isEqualTo("no-store");
        assertThat(c.getHeaderField("X-Accel-Buffering")).isEqualTo("no");
        var reader = frames(c);
        assertThat(reader.next()).containsExactly(JPEG);
        assertThat(reader.next()).containsExactly(JPEG);
        assertThat(relay.viewerCount()).isEqualTo(1);
        c.disconnect();
        await(() -> relay.viewerCount() == 0 && !relay.upstreamActive());
        assertThat(camera.disconnected.await(5, TimeUnit.SECONDS)).as("upstream socket closed").isTrue();
        assertThat(camera.connections.get()).isEqualTo(1);
    }

    @Test void viewersShareOneUpstreamConnection() throws Exception {
        var a = stream(owner); var b = stream(owner);
        var ra = frames(a); var rb = frames(b);
        assertThat(ra.next()).containsExactly(JPEG);
        assertThat(rb.next()).containsExactly(JPEG);
        assertThat(camera.connections.get()).isEqualTo(1);
        a.disconnect();
        assertThat(rb.next()).as("remaining viewer keeps streaming").containsExactly(JPEG);
        b.disconnect();
    }

    @Test void unauthorizedViewersAreRejectedBeforeAnyUpstreamFetch() throws Exception {
        assertThat(response(stream(null)).status()).isEqualTo(401);
        var outsiderResponse = response(stream(outsider));
        assertThat(outsiderResponse.status()).isEqualTo(403);
        assertThat(outsiderResponse.body()).contains("HOUSE_ACCESS_DENIED");
        var memberResponse = response(stream(member));
        assertThat(memberResponse.status()).isEqualTo(403);
        assertThat(memberResponse.body()).contains("HOUSE_POLICY_DENIED");
        assertThat(response(open(owner, "/api/robots/999999/camera/stream")).body()).contains("ROBOT_NOT_FOUND");
        var unconfigured = response(open(owner, "/api/robots/" + otherRobot + "/camera/stream"));
        assertThat(unconfigured.status()).isEqualTo(404);
        assertThat(unconfigured.body()).contains("CAMERA_NOT_CONFIGURED");
        assertThat(camera.connections.get()).isZero();
    }

    @Test void systemAdminIsBlockedFromHouseCameras() throws Exception {
        var admin = new TransactionTemplate(manager).execute(tx -> {
            var a = account("Admin"); a.setSystemRole(SystemRole.ADMIN); return accounts.saveAndFlush(a).getAccountId();
        });
        var r = response(stream(admin));
        assertThat(r.status()).isEqualTo(403);
        assertThat(r.body()).contains("ADMIN_HOUSE_ACCESS_DENIED");
        assertThat(camera.connections.get()).isZero();
    }

    @Test void memberCanWatchWhenHousePolicyAllowsLiveView() throws Exception {
        var p = new HouseAccessPolicy(); p.setHouseId(house); p.setMemberLiveViewEnabled(true); policies.saveAndFlush(p);
        var c = stream(member);
        assertThat(c.getResponseCode()).isEqualTo(200);
        assertThat(frames(c).next()).containsExactly(JPEG);
        c.disconnect();
    }

    @Test void requestCannotChooseTheUpstreamUrl() throws Exception {
        var c = open(owner, "/api/robots/" + robot + "/camera/stream?url=http://127.0.0.1:1/x&streamUrl=http://169.254.169.254/");
        assertThat(c.getResponseCode()).isEqualTo(200);
        assertThat(frames(c).next()).containsExactly(JPEG);
        assertThat(camera.connections.get()).as("configured mock camera served the request").isEqualTo(1);
        c.disconnect();
    }

    @Test void offlineCameraIsAJsonErrorNotAnEmptyStream() throws Exception {
        int closedPort;
        try (var s = new ServerSocket(0)) { closedPort = s.getLocalPort(); }
        settings.setStreamUrl("http://127.0.0.1:" + closedPort + "/stream");
        var r = response(stream(owner));
        assertThat(r.status()).isEqualTo(503);
        assertThat(r.body()).contains("CAMERA_UNAVAILABLE");
    }

    @Test void silentCameraTimesOut() throws Exception {
        camera.silent = true; // 200 + headers, then no frame for longer than the frame timeout
        var r = response(stream(owner));
        assertThat(r.status()).isEqualTo(503);
        assertThat(r.body()).contains("CAMERA_UNAVAILABLE");
    }

    @Test void cameraDisconnectEndsTheBrowserStream() throws Exception {
        camera.frames = 3;
        var c = stream(owner);
        var reader = frames(c);
        int received = 0;
        while (reader.next() != null) received++;
        assertThat(received).isBetween(1, 3);
        c.disconnect();
    }

    @Test void oversizedFramesAreNeverForwarded() throws Exception {
        settings.setMaxFrameBytes(1024);
        camera.frame = new byte[4096];
        var r = response(stream(owner));
        assertThat(r.status()).isEqualTo(503);
        settings.setMaxFrameBytes(2 * 1024 * 1024);
    }

    @Test void viewerLimitIsEnforced() throws Exception {
        settings.setMaxViewers(1);
        var first = stream(owner);
        assertThat(frames(first).next()).containsExactly(JPEG);
        var second = response(stream(owner));
        assertThat(second.status()).isEqualTo(503);
        assertThat(second.body()).contains("CAMERA_BUSY");
        first.disconnect();
    }

    @Test void sessionEndsAfterMaxDurationSoClientsReauthorize() throws Exception {
        settings.setMaxSession(Duration.ofMillis(300));
        var c = stream(owner);
        var reader = frames(c);
        long started = System.nanoTime();
        while (reader.next() != null) { }
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
        c.disconnect();
    }

    @Test void configRejectsUrlsWithCredentialsOrNonHttpSchemes() {
        for (var bad : new String[]{"file:///etc/passwd", "http://user:pw@127.0.0.1/stream", "ftp://127.0.0.1/stream", "/stream"}) {
            var s = new RobotCameraSettings(); s.setStreamUrl(bad);
            assertThatThrownBy(() -> new RobotCameraRelay(s, robots, null)).as(bad).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
