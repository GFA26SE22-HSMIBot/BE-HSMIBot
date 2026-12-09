package com.hsmibot.account;

import com.hsmibot.account.entity.AccountStatus;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.service.EmailService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AccountAvatarUploadTest {

    @TempDir
    static Path tempAvatarDir;

    @DynamicPropertySource
    static void registerAvatarDir(DynamicPropertyRegistry registry) {
        registry.add("app.avatar.storage-root", () -> tempAvatarDir.toString());
    }

    @MockitoBean
    EmailService mail;

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    AccountRepository accounts;

    private String authenticateAndGetAccessToken(String email) throws Exception {
        mvc.perform(post("/api/auth/register")
                        .header("X-Client-Type", "mobile")
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of(
                                "email", email,
                                "password", "password123",
                                "fullName", "Người dùng thử"
                        ))))
                .andExpect(status().isCreated());

        var account = accounts.findByEmail(email).orElseThrow();
        account.setEmailVerifiedAt(Instant.now());
        account.setStatus(AccountStatus.ACTIVE);
        accounts.saveAndFlush(account);

        var loginResult = mvc.perform(post("/api/auth/login")
                        .header("X-Client-Type", "mobile")
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of(
                                "email", email,
                                "password", "password123"
                        ))))
                .andExpect(status().isOk())
                .andReturn();

        var parsed = json.readValue(loginResult.getResponse().getContentAsString(), Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) parsed.get("data");
        return String.valueOf(data.get("accessToken"));
    }

    private byte[] createSamplePngBytes() throws Exception {
        var img = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        var out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    @Test
    void uploadAvatarServesImageAndPersistsOnProfileUpdate() throws Exception {
        String token = authenticateAndGetAccessToken(UUID.randomUUID() + "@example.com");
        byte[] pngBytes = createSamplePngBytes();

        var filePart = new MockMultipartFile("file", "avatar.png", "image/png", pngBytes);
        var uploadResult = mvc.perform(multipart("/api/accounts/me/avatar")
                        .file(filePart)
                        .header("Authorization", "Bearer " + token)
                        .header("X-Client-Type", "mobile"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.avatarUrl").isString())
                .andReturn();

        var uploadMap = json.readValue(uploadResult.getResponse().getContentAsString(), Map.class);
        @SuppressWarnings("unchecked")
        String avatarUrl = String.valueOf(((Map<String, Object>) uploadMap.get("data")).get("avatarUrl"));
        assertThat(avatarUrl).startsWith("/api/accounts/avatars/account-").endsWith(".png");

        // Avatar URL should be publicly fetchable for <img> / <Image> rendering.
        mvc.perform(get(avatarUrl))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/png"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));

        // Updating profile fullName while keeping the uploaded internal avatarUrl must succeed.
        mvc.perform(put("/api/accounts/me")
                        .header("Authorization", "Bearer " + token)
                        .header("X-Client-Type", "mobile")
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of(
                                "fullName", "Nguyễn Thành",
                                "phone", "0901234567",
                                "avatarUrl", avatarUrl
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fullName").value("Nguyễn Thành"))
                .andExpect(jsonPath("$.data.avatarUrl").value(avatarUrl));
    }

    @Test
    void rejectsEmptyOrNonImageAvatarUpload() throws Exception {
        String token = authenticateAndGetAccessToken(UUID.randomUUID() + "@example.com");

        var emptyPart = new MockMultipartFile("file", "empty.png", "image/png", new byte[0]);
        mvc.perform(multipart("/api/accounts/me/avatar")
                        .file(emptyPart)
                        .header("Authorization", "Bearer " + token)
                        .header("X-Client-Type", "mobile"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_IMAGE"));

        var textPart = new MockMultipartFile("file", "not-image.txt", "text/plain", "hello".getBytes());
        mvc.perform(multipart("/api/accounts/me/avatar")
                        .file(textPart)
                        .header("Authorization", "Bearer " + token)
                        .header("X-Client-Type", "mobile"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_IMAGE_TYPE"));
    }

    @Test
    void uploadAvatarBase64ServesImageAndUpdatesProfile() throws Exception {
        String token = authenticateAndGetAccessToken(UUID.randomUUID() + "@example.com");
        String dataUrl = "data:image/png;base64," + Base64.getEncoder().encodeToString(createSamplePngBytes());

        var result = mvc.perform(post("/api/accounts/me/avatar")
                        .header("Authorization", "Bearer " + token)
                        .header("X-Client-Type", "mobile")
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("dataUrl", dataUrl))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.avatarUrl").isString())
                .andReturn();

        var parsed = json.readValue(result.getResponse().getContentAsString(), Map.class);
        @SuppressWarnings("unchecked")
        String avatarUrl = String.valueOf(((Map<String, Object>) parsed.get("data")).get("avatarUrl"));
        assertThat(avatarUrl).startsWith("/api/accounts/avatars/account-").endsWith(".png");

        mvc.perform(get(avatarUrl))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/png"));
    }
}
