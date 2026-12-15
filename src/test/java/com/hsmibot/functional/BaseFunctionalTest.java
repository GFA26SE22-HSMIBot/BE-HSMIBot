package com.hsmibot.functional;

import com.hsmibot.account.entity.Account;
import com.hsmibot.account.entity.AccountStatus;
import com.hsmibot.account.entity.SystemRole;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.repository.AccountIdentityRepository;
import com.hsmibot.auth.repository.EmailVerificationRepository;
import com.hsmibot.auth.repository.RefreshTokenRepository;
import com.hsmibot.auth.service.EmailService;
import com.hsmibot.auth.service.EmailVerificationService;
import com.hsmibot.auth.service.GoogleTokenVerifier;
import com.hsmibot.auth.service.JwtService;
import com.hsmibot.face.recognition.FaceAiClient;
import com.hsmibot.house.entity.House;
import com.hsmibot.house.entity.HouseMember;
import com.hsmibot.house.entity.MemberRole;
import com.hsmibot.house.entity.MemberStatus;
import com.hsmibot.house.repository.HouseMemberRepository;
import com.hsmibot.house.repository.HouseRepository;
import com.hsmibot.media.service.MediaStorage;
import com.hsmibot.media.service.MediaUploadRecovery;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.workflow.mqtt.MqttSettings;
import com.hsmibot.workflow.mqtt.MqttWire;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(properties = {
        "app.robot.mqtt.enabled=false",
        "app.schedule.enabled=false",
        "app.auth.allow-account-header=false",
        "app.robot.gateway.shared-secret=functional-gateway-key"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class BaseFunctionalTest {
    protected static final String GATEWAY_KEY = "functional-gateway-key";
    protected static final Path FACE_ROOT = createTempDir("func-face-");
    protected static final Path MAP_ROOT = createTempDir("func-map-");
    protected static final Path MEDIA_ROOT = createTempDir("func-media-");
    protected static final Path AVATAR_ROOT = createTempDir("func-avatar-");
    private static final AtomicInteger IP_SEQ = new AtomicInteger(10);
    private static volatile String cachedDefaultPasswordHash;

    private static Path createTempDir(String prefix) {
        try {
            return Files.createTempDirectory(prefix).toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void registerStorageProperties(DynamicPropertyRegistry registry) {
        registry.add("app.face.storage-root", () -> FACE_ROOT.toString());
        registry.add("app.mapping.storage-root", () -> MAP_ROOT.toString());
        registry.add("app.media.local.root", () -> MEDIA_ROOT.toString());
        registry.add("app.avatar.storage-root", () -> AVATAR_ROOT.toString());
        registry.add("app.media.min-free-bytes", () -> "0");
    }

    @Autowired protected MockMvc mvc;
    @Autowired protected JsonMapper json;
    @Autowired protected JwtService jwt;
    @Autowired protected PasswordEncoder passwords;
    @Autowired protected AccountRepository accounts;
    @Autowired protected EmailVerificationRepository verifications;
    @Autowired protected AccountIdentityRepository identities;
    @Autowired protected RefreshTokenRepository refreshTokens;
    @Autowired protected EmailVerificationService verificationService;
    @Autowired protected HouseRepository houses;
    @Autowired protected HouseMemberRepository members;
    @Autowired protected RobotRepository robots;
    @Autowired protected MqttSettings mqttSettings;
    @Autowired protected PlatformTransactionManager txManager;

    @MockitoBean protected EmailService mail;
    @MockitoBean protected GoogleTokenVerifier google;
    @MockitoBean protected MqttWire wire;
    @MockitoBean protected MediaUploadRecovery uploadRecovery;
    @MockitoBean protected MediaStorage mediaStorage;
    @MockitoSpyBean protected FaceAiClient ai;

    protected final Map<String, String> deliveredOtps = new ConcurrentHashMap<>();
    protected final Map<String, byte[]> mediaBytes = new ConcurrentHashMap<>();
    protected final Map<String, byte[]> stagedBytes = new ConcurrentHashMap<>();
    protected String clientIp;

    @BeforeEach
    void initBaseFixtures() {
        int octet = (IP_SEQ.incrementAndGet() % 200) + 20;
        int subnet = (IP_SEQ.get() / 200) % 250;
        clientIp = "198.51." + subnet + "." + octet;
        deliveredOtps.clear();
        mediaBytes.clear();
        stagedBytes.clear();
        reset(mail, google, wire, ai, mediaStorage);
        doAnswer(inv -> {
            deliveredOtps.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(mail).sendOtp(anyString(), anyString());
        when(wire.ready()).thenReturn(true);
        configureInMemoryMediaStorage();
    }

    private void configureInMemoryMediaStorage() {
        try {
            when(mediaStorage.stage(anyString(), any(), anyLong())).thenAnswer(call -> {
                String token = call.getArgument(0);
                byte[] bytes = ((java.io.InputStream) call.getArgument(1)).readAllBytes();
                long expected = call.getArgument(2);
                if (bytes.length != expected) throw new IOException("size mismatch");
                if (stagedBytes.putIfAbsent(token, bytes) != null) throw new java.nio.file.FileAlreadyExistsException(token);
                return new MediaStorage.StagedObject(token, bytes.length, sha256Hex(bytes));
            });
            when(mediaStorage.inspectStaging(anyString())).thenAnswer(call -> {
                String token = call.getArgument(0);
                byte[] bytes = stagedBytes.get(token);
                if (bytes == null) throw new java.nio.file.NoSuchFileException(token);
                return new MediaStorage.StagedObject(token, bytes.length, sha256Hex(bytes));
            });
            when(mediaStorage.publish(anyString(), anyString(), any())).thenAnswer(call -> {
                String key = call.getArgument(0);
                String type = call.getArgument(1);
                MediaStorage.StagedObject staged = call.getArgument(2);
                byte[] bytes = stagedBytes.get(staged.token());
                if (bytes == null) throw new java.nio.file.NoSuchFileException(staged.token());
                byte[] previous = mediaBytes.putIfAbsent(key, bytes);
                if (previous != null && !java.util.Arrays.equals(previous, bytes)) throw new java.nio.file.FileAlreadyExistsException(key);
                return new MediaStorage.StoredObject(key, type, bytes.length, sha256Hex(bytes));
            });
            when(mediaStorage.inspect(anyString(), anyString())).thenAnswer(call -> {
                String key = call.getArgument(0);
                String type = call.getArgument(1);
                byte[] bytes = mediaBytes.get(key);
                if (bytes == null) throw new java.nio.file.NoSuchFileException(key);
                return new MediaStorage.StoredObject(key, type, bytes.length, sha256Hex(bytes));
            });
            when(mediaStorage.inspectForDelete(anyString(), anyString())).thenAnswer(call -> {
                String key = call.getArgument(0);
                String type = call.getArgument(1);
                byte[] bytes = mediaBytes.get(key);
                if (bytes == null) throw new java.nio.file.NoSuchFileException(key);
                return new MediaStorage.DeleteEvidence(new MediaStorage.StoredObject(key, type, bytes.length, sha256Hex(bytes)), 0, 0, "test");
            });
            when(mediaStorage.exists(anyString())).thenAnswer(call -> mediaBytes.containsKey((String) call.getArgument(0)));
            doAnswer(call -> { mediaBytes.remove((String) call.getArgument(0)); return null; }).when(mediaStorage).delete(anyString());
            doAnswer(call -> { stagedBytes.remove((String) call.getArgument(0)); return null; }).when(mediaStorage).cleanup(anyString());
            when(mediaStorage.store(anyString(), anyString(), any(), anyLong())).thenAnswer(call -> {
                String key = call.getArgument(0);
                String type = call.getArgument(1);
                byte[] bytes = ((java.io.InputStream) call.getArgument(2)).readAllBytes();
                mediaBytes.put(key, bytes);
                return new MediaStorage.StoredObject(key, type, bytes.length, sha256Hex(bytes));
            });
            when(mediaStorage.open(anyString())).thenAnswer(call -> {
                byte[] bytes = mediaBytes.get((String) call.getArgument(0));
                if (bytes == null) throw new java.nio.file.NoSuchFileException((String) call.getArgument(0));
                return new java.io.ByteArrayInputStream(bytes);
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    protected String nextIp() {
        int octet = (IP_SEQ.incrementAndGet() % 200) + 20;
        int subnet = (IP_SEQ.get() / 200) % 250;
        return "198.51." + subnet + "." + octet;
    }

    protected Account createActiveAccount(String fullName, String rawPassword, SystemRole role) {
        Account a = new Account();
        a.setEmail(UUID.randomUUID() + "@example.com");
        a.setFullName(fullName);
        a.setStatus(AccountStatus.ACTIVE);
        a.setSystemRole(role);
        a.setEmailVerifiedAt(Instant.now());
        if (rawPassword != null) {
            if ("Password123!".equals(rawPassword)) {
                if (cachedDefaultPasswordHash == null) {
                    cachedDefaultPasswordHash = passwords.encode(rawPassword);
                }
                a.setPasswordHash(cachedDefaultPasswordHash);
            } else {
                a.setPasswordHash(passwords.encode(rawPassword));
            }
        }
        a.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        a.setUpdatedAt(a.getCreatedAt());
        return accounts.saveAndFlush(a);
    }

    protected Account createActiveUser(String fullName) {
        return createActiveAccount(fullName, "Password123!", SystemRole.USER);
    }

    protected House createHouse(Account owner, String name) {
        House h = new House();
        h.setOwnerAccount(owner);
        h.setHouseName(name);
        h.setAddress("123 Functional St");
        h.setStatus("ACTIVE");
        h = houses.saveAndFlush(h);
        HouseMember hm = new HouseMember();
        hm.setHouse(h);
        hm.setAccount(owner);
        hm.setRole(MemberRole.OWNER);
        hm.setStatus(MemberStatus.ACTIVE);
        hm.setDisplayName(owner.getFullName());
        hm.setJoinedAt(LocalDateTime.now(ZoneOffset.UTC));
        hm.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        members.saveAndFlush(hm);
        return h;
    }

    protected HouseMember joinMember(House house, Account account, String displayName) {
        HouseMember hm = new HouseMember();
        hm.setHouse(house);
        hm.setAccount(account);
        hm.setRole(MemberRole.MEMBER);
        hm.setStatus(MemberStatus.ACTIVE);
        hm.setDisplayName(displayName);
        hm.setJoinedAt(LocalDateTime.now(ZoneOffset.UTC));
        hm.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        return members.saveAndFlush(hm);
    }

    protected HouseMember addResident(House house, String displayName) {
        HouseMember hm = new HouseMember();
        hm.setHouse(house);
        hm.setRole(MemberRole.MEMBER);
        hm.setStatus(MemberStatus.ACTIVE);
        hm.setDisplayName(displayName);
        hm.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        return members.saveAndFlush(hm);
    }

    protected Robot createRobot(House house, String name) {
        Robot r = new Robot();
        r.setHouse(house);
        r.setRobotName(name);
        r.setSerialNumber("SN-" + UUID.randomUUID());
        r.setStatus("OFFLINE");
        r.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        r.setUpdatedAt(LocalDateTime.now(ZoneOffset.UTC));
        return robots.saveAndFlush(r);
    }

    protected String bearer(Long accountId) {
        return "Bearer " + jwt.issue(accountId);
    }

    protected ResultActions postMobile(String path, Object body) throws Exception {
        return mvc.perform(post(path)
                .header("X-Client-Type", "mobile")
                .with(req -> { req.setRemoteAddr(clientIp); return req; })
                .contentType("application/json")
                .content(json.writeValueAsString(body)));
    }

    protected ResultActions postWeb(String path, Object body, Cookie... cookies) throws Exception {
        MockHttpServletRequestBuilder b = post(path)
                .header("X-Client-Type", "web")
                .header("Origin", "http://localhost:3000")
                .with(req -> { req.setRemoteAddr(clientIp); return req; })
                .contentType("application/json")
                .content(json.writeValueAsString(body));
        if (cookies != null && cookies.length > 0) {
            b.cookie(cookies);
        }
        return mvc.perform(b);
    }

    protected ResultActions performAs(Long accountId, MockHttpServletRequestBuilder builder) throws Exception {
        return mvc.perform(builder.header("Authorization", bearer(accountId))
                .header("Origin", "http://localhost:3000")
                .with(req -> { req.setRemoteAddr(clientIp); return req; }));
    }

    protected ResultActions performAs(Long accountId, org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder builder) throws Exception {
        return mvc.perform(builder.header("Authorization", bearer(accountId))
                .header("Origin", "http://localhost:3000")
                .with(req -> { req.setRemoteAddr(clientIp); return req; }));
    }

    protected ResultActions postJsonAs(Long accountId, String path, Object body) throws Exception {
        return performAs(accountId, post(path)
                .contentType("application/json")
                .content(json.writeValueAsString(body)));
    }

    protected ResultActions putJsonAs(Long accountId, String path, Object body) throws Exception {
        return performAs(accountId, put(path)
                .contentType("application/json")
                .content(json.writeValueAsString(body)));
    }

    protected JsonNode dataNode(ResultActions actions) throws Exception {
        String body = actions.andReturn().getResponse().getContentAsString();
        return json.readTree(body).path("data");
    }

    protected byte[] samplePngBytes(int size, int rgbSeed) throws IOException {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        img.setRGB(1, 1, rgbSeed);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }
}
