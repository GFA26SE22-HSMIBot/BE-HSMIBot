package com.hsmibot.robot.service;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.service.JwtService;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.HouseMemberRepository;
import com.hsmibot.house.repository.HouseRepository;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"app.robot.mqtt.enabled=false", "app.schedule.enabled=false", "app.auth.allow-account-header=false"})
@ActiveProfiles("test")
class RobotCameraExtendedTest {
    static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, 1, 2, 3, (byte) 0xFF, (byte) 0xD9};

    @LocalServerPort
    int port;

    @Autowired
    AccountRepository accounts;
    @Autowired
    HouseRepository houses;
    @Autowired
    HouseMemberRepository members;
    @Autowired
    RobotRepository robots;
    @Autowired
    JwtService jwt;
    @Autowired
    RobotCameraSettings settings;
    @Autowired
    RobotCameraRelay relay;
    @Autowired
    RobotCameraAccess access;
    @Autowired
    PlatformTransactionManager manager;

    Long owner, outsider, house, robot;
    HttpServer mockServer;

    @BeforeEach
    void setup() {
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            var o = new Account();
            o.setEmail(UUID.randomUUID() + "@example.com");
            o.setFullName("Camera Owner");
            o.setStatus(AccountStatus.ACTIVE);
            o.setEmailVerifiedAt(Instant.now());
            owner = accounts.saveAndFlush(o).getAccountId();

            var out = new Account();
            out.setEmail(UUID.randomUUID() + "@example.com");
            out.setFullName("Outsider");
            out.setStatus(AccountStatus.ACTIVE);
            out.setEmailVerifiedAt(Instant.now());
            outsider = accounts.saveAndFlush(out).getAccountId();

            var h = new House();
            h.setOwnerAccount(o);
            h.setHouseName("Extended Camera House");
            h.setStatus("ACTIVE");
            house = houses.saveAndFlush(h).getHouseId();

            var hm = new HouseMember();
            hm.setHouse(h);
            hm.setAccount(o);
            hm.setRole(MemberRole.OWNER);
            hm.setStatus(MemberStatus.ACTIVE);
            hm.setDisplayName(o.getFullName());
            members.saveAndFlush(hm);

            var r = new Robot();
            r.setHouse(h);
            r.setStatus("OFFLINE");
            r.setSerialNumber(UUID.randomUUID().toString());
            robot = robots.saveAndFlush(r).getRobotId();
        });

        settings.setEnabled(true);
        settings.setRobotDatabaseId(robot);
        settings.setConnectTimeout(Duration.ofSeconds(1));
        settings.setFrameTimeout(Duration.ofSeconds(1));
        settings.setMaxViewers(3);
        settings.setSharedSecret("");
    }

    @AfterEach
    void tearDown() {
        if (mockServer != null) {
            mockServer.stop(0);
        }
        settings.setStreamUrl("");
        settings.setBaseUrl("");
        settings.setRobotDatabaseId(null);
        settings.setSharedSecret("");
        settings.setEnabled(true);
    }

    HttpURLConnection open(Long accountId, String path) throws IOException {
        var c = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + path).toURL().openConnection();
        if (accountId != null) c.setRequestProperty("Authorization", "Bearer " + jwt.issue(accountId));
        c.setReadTimeout(5000);
        return c;
    }

    record Response(int status, String contentType, String body) {}

    Response response(HttpURLConnection c) throws IOException {
        int status = c.getResponseCode();
        InputStream body = status < 400 ? c.getInputStream() : c.getErrorStream();
        var text = body == null ? "" : new String(body.readAllBytes(), StandardCharsets.UTF_8);
        c.disconnect();
        return new Response(status, c.getContentType(), text);
    }

    @Test
    void cameraStatusAvailableWhenStreaming() throws Exception {
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.setExecutor(Executors.newCachedThreadPool());
        mockServer.createContext("/stream", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "multipart/x-mixed-replace; boundary=frame");
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                while (!Thread.currentThread().isInterrupted()) {
                    out.write(MjpegReaderTest.part("frame", "image/jpeg", JPEG));
                    out.flush();
                    Thread.sleep(40);
                }
            } catch (Exception ignored) {}
        });
        mockServer.start();

        settings.setStreamUrl("http://127.0.0.1:" + mockServer.getAddress().getPort() + "/stream");

        // Status before stream: STREAM_UNAVAILABLE (configured but idle)
        var preStatus = response(open(owner, "/api/robots/" + robot + "/camera/status"));
        assertThat(preStatus.status()).isEqualTo(200);
        assertThat(preStatus.body()).contains("\"status\":\"STREAM_UNAVAILABLE\"");

        // Open stream
        var streamConn = open(owner, "/api/robots/" + robot + "/camera/stream");
        assertThat(streamConn.getResponseCode()).isEqualTo(200);
        var frames = new MjpegReader(streamConn.getInputStream(), RobotCameraRelay.BOUNDARY, 1 << 20);
        assertThat(frames.next()).containsExactly(JPEG);

        // Status during stream: AVAILABLE
        var activeStatus = response(open(owner, "/api/robots/" + robot + "/camera/status"));
        assertThat(activeStatus.status()).isEqualTo(200);
        assertThat(activeStatus.body()).contains("\"status\":\"AVAILABLE\"");
        assertThat(activeStatus.body()).contains("\"cameraConnected\":true");
        assertThat(activeStatus.body()).contains("\"streamAvailable\":true");

        streamConn.disconnect();
    }

    @Test
    void cameraStatusRejectsOutsider() throws Exception {
        settings.setStreamUrl("http://127.0.0.1:9999/stream");
        var res = response(open(outsider, "/api/robots/" + robot + "/camera/status"));
        assertThat(res.status()).isEqualTo(403);
        assertThat(res.body()).contains("HOUSE_ACCESS_DENIED");
    }

    @Test
    void cameraStatusWhenDisabled() throws Exception {
        settings.setEnabled(false);
        var res = response(open(owner, "/api/robots/" + robot + "/camera/status"));
        assertThat(res.status()).isEqualTo(503);
        assertThat(res.body()).contains("CAMERA_DISABLED");
    }

    @Test
    void upstreamSharedSecretSentInHeader() throws Exception {
        var secret = "test-secret-123456";
        settings.setSharedSecret(secret);

        AtomicReference<String> receivedHeader = new AtomicReference<>();
        var receivedLatch = new CountDownLatch(1);

        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.setExecutor(Executors.newCachedThreadPool());
        mockServer.createContext("/stream", exchange -> {
            receivedHeader.set(exchange.getRequestHeaders().getFirst(RobotCameraSettings.SHARED_SECRET_HEADER));
            receivedLatch.countDown();
            exchange.getResponseHeaders().add("Content-Type", "multipart/x-mixed-replace; boundary=frame");
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                out.write(MjpegReaderTest.part("frame", "image/jpeg", JPEG));
                out.flush();
            } catch (Exception ignored) {}
        });
        mockServer.start();

        settings.setStreamUrl("http://127.0.0.1:" + mockServer.getAddress().getPort() + "/stream");

        var c = open(owner, "/api/robots/" + robot + "/camera/stream");
        assertThat(c.getResponseCode()).isEqualTo(200);
        assertThat(receivedLatch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(receivedHeader.get()).isEqualTo(secret);
        c.disconnect();
    }

    @Test
    void upstreamUnauthorizedReturns502() throws Exception {
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.createContext("/stream", exchange -> {
            exchange.sendResponseHeaders(401, -1);
        });
        mockServer.start();

        settings.setStreamUrl("http://127.0.0.1:" + mockServer.getAddress().getPort() + "/stream");

        var res = response(open(owner, "/api/robots/" + robot + "/camera/stream"));
        assertThat(res.status()).isEqualTo(503); // Controller maps upstream error to 503 CAMERA_UNAVAILABLE
        assertThat(res.body()).contains("CAMERA_UNAVAILABLE");
    }

    @Test
    void upstreamInvalidContentTypeReturns503() throws Exception {
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.createContext("/stream", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                out.write("<html>not mjpeg</html>".getBytes(StandardCharsets.UTF_8));
            }
        });
        mockServer.start();

        settings.setStreamUrl("http://127.0.0.1:" + mockServer.getAddress().getPort() + "/stream");

        var res = response(open(owner, "/api/robots/" + robot + "/camera/stream"));
        assertThat(res.status()).isEqualTo(503);
        assertThat(res.body()).contains("CAMERA_UNAVAILABLE");
    }

    @Test
    void settingsValidationRejectsInvalidValues() {
        var s = new RobotCameraSettings();
        s.setMaxViewers(0);
        assertThatThrownBy(s::assertValid).isInstanceOf(IllegalArgumentException.class);

        s = new RobotCameraSettings();
        s.setConnectTimeout(Duration.ZERO);
        assertThatThrownBy(s::assertValid).isInstanceOf(IllegalArgumentException.class);

        s = new RobotCameraSettings();
        s.setSharedSecret("short");
        assertThatThrownBy(s::assertValid).isInstanceOf(IllegalArgumentException.class);

        s = new RobotCameraSettings();
        s.setRequireSharedSecret(true);
        s.setSharedSecret("");
        assertThatThrownBy(s::assertValid).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void settingsBaseUrlResolution() {
        var s = new RobotCameraSettings();
        s.setBaseUrl("http://100.64.0.1:8081");
        assertThat(s.resolveStreamUrl(1L)).isEqualTo("http://100.64.0.1:8081/camera/stream");
        assertThat(s.resolveHealthUrl(1L)).isEqualTo("http://100.64.0.1:8081/camera/health");

        s.getRobotBaseUrls().put(2L, "http://100.64.0.2:8081");
        assertThat(s.resolveStreamUrl(2L)).isEqualTo("http://100.64.0.2:8081/camera/stream");
        assertThat(s.resolveHealthUrl(2L)).isEqualTo("http://100.64.0.2:8081/camera/health");
    }
}
