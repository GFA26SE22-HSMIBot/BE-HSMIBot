package com.hsmibot.face.live;

import com.hsmibot.account.entity.Account;
import com.hsmibot.account.entity.AccountStatus;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.service.JwtService;
import com.hsmibot.face.live.repository.FaceVisitorEmbeddingRepository;
import com.hsmibot.face.live.repository.FaceVisitorImageRepository;
import com.hsmibot.face.recognition.FaceAiClient;
import com.hsmibot.face.service.PrivateFaceStorage;
import com.hsmibot.house.dto.HouseDtos.HouseWrite;
import com.hsmibot.house.service.HouseService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A visitor is registered from three photos; the household-member flow keeps its five. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FaceVisitorSinglePhotoIntegrationTest {
    static final Path ROOT = temp();
    static Path temp() {
        try { return Files.createTempDirectory("face-visitor-test-").toRealPath(); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry p) {
        p.add("app.face.storage-root", () -> ROOT.toString());
    }

    @Autowired HouseService houses;
    @Autowired AccountRepository accounts;
    @Autowired FaceVisitorService visitors;
    @Autowired FaceVisitorEmbeddingRepository embeddings;
    @Autowired FaceVisitorImageRepository images;
    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    @MockitoSpyBean FaceAiClient ai;
    @MockitoSpyBean PrivateFaceStorage storage;

    Long owner, house;

    @BeforeEach void setup() {
        var account = new Account();
        account.setEmail(UUID.randomUUID() + "@example.com");
        account.setFullName("Fixture");
        account.setStatus(AccountStatus.ACTIVE);
        account.setEmailVerifiedAt(Instant.now());
        account.setPasswordHash("fixture");
        account.setCreatedAt(LocalDateTime.now());
        account.setUpdatedAt(account.getCreatedAt());
        owner = accounts.saveAndFlush(account).getAccountId();
        house = houses.create(owner, new HouseWrite("Visitor fixture", null, null)).house().houseId();
    }

    MockMultipartFile photo(String part, int seed) throws IOException {
        var image = new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB);
        image.setRGB(10, 10, seed);
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return new MockMultipartFile(part, "untrusted-name.png", "image/png", out.toByteArray());
    }

    List<MockMultipartFile> photos(int count) throws IOException {
        var result = new ArrayList<MockMultipartFile>();
        for (int slot = 1; slot <= count; slot++) result.add(photo("slot" + slot, 1000 * slot));
        return result;
    }

    void aiAccepts(int count) {
        float[] vector = new float[FaceAiClient.EMBEDDING_SIZE];
        vector[0] = 1;
        var vectors = new ArrayList<float[]>();
        for (int i = 0; i < count; i++) vectors.add(vector);
        doReturn(new FaceAiClient.Enrollment("a".repeat(64), vectors)).when(ai).enroll(anyList());
    }

    @Test void threePhotosRegisterAnActiveVisitorWithThreeVectors() throws Exception {
        aiAccepts(3);
        var view = visitors.register(owner, house, "Courier", new ArrayList<>(photos(3)));
        assertThat(view.status()).isEqualTo("ACTIVE");
        var id = view.faceVisitorId();
        assertThat(images.findByFaceVisitorIdOrderBySourceSlot(id)).hasSize(3);
        assertThat(embeddings.findByFaceVisitorIdInAndModelFingerprint(List.of(id), "a".repeat(64)))
                .hasSize(3).allMatch(e -> e.getSourceSlot() >= 1 && e.getSourceSlot() <= 3 && "READY".equals(e.getStatus()));
    }

    @Test void restEndpointNeedsThreeSlots() throws Exception {
        aiAccepts(3);
        var request = multipart("/api/houses/" + house + "/visitors")
                .file(photo("slot1", 7))
                .file(photo("slot2", 8))
                .file(photo("slot3", 9))
                .file(new MockMultipartFile("displayName", "", "text/plain", "Guest".getBytes()))
                .header("Authorization", "Bearer " + jwt.issue(owner));
        mvc.perform(request).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.displayName").value("Guest"));
    }

    @Test void legacyClientsSendingAllFivePhotosStillWork() throws Exception {
        aiAccepts(5);
        var view = visitors.register(owner, house, "Legacy", new ArrayList<>(photos(5)));
        assertThat(view.status()).isEqualTo("ACTIVE");
        assertThat(images.findByFaceVisitorIdOrderBySourceSlot(view.faceVisitorId())).hasSize(5);
    }

    @Test void noPhotoOrAnIncompleteSetIsRejectedBeforeAnythingIsStored() throws Exception {
        for (int count : new int[] {0, 1, 2, 4}) {
            var files = new ArrayList<org.springframework.web.multipart.MultipartFile>(photos(count));
            assertThatThrownBy(() -> visitors.register(owner, house, "Bad", files))
                    .hasMessageContaining("3 ảnh");
        }
        assertThat(visitors.list(owner, house)).isEmpty();
    }

    @Test void aiOutageKeepsThePhotosPendingAndTheRetryActivatesThem() throws Exception {
        doThrow(new FaceAiClient.UnavailableException("AI_UNAVAILABLE")).when(ai).enroll(anyList());
        var view = visitors.register(owner, house, "Later", new ArrayList<>(photos(3)));
        assertThat(view.status()).isEqualTo("PENDING");

        doReturn(true).when(ai).configured();
        aiAccepts(3);
        visitors.retryPending();
        assertThat(visitors.list(owner, house)).singleElement().satisfies(v -> assertThat(v.status()).isEqualTo("ACTIVE"));
        assertThat(embeddings.findByFaceVisitorIdInAndModelFingerprint(List.of(view.faceVisitorId()), "a".repeat(64)))
                .hasSize(3);
    }
}
