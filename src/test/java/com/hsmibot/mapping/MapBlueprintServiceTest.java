package com.hsmibot.mapping;

import com.hsmibot.account.entity.Account;
import com.hsmibot.account.entity.AccountStatus;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.house.entity.House;
import com.hsmibot.house.entity.HouseMember;
import com.hsmibot.house.entity.MemberRole;
import com.hsmibot.house.entity.MemberStatus;
import com.hsmibot.house.repository.HouseMemberRepository;
import com.hsmibot.house.repository.HouseRepository;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.repository.MapRepository;
import com.hsmibot.mapping.service.MapStorage;
import com.hsmibot.media.service.MediaUploadRecovery;
import com.hsmibot.workflow.mqtt.MqttWire;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "app.robot.mqtt.enabled=false",
    "app.schedule.enabled=false",
    "app.auth.allow-account-header=false"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MapBlueprintServiceTest {

    @Autowired private AccountRepository accounts;
    @Autowired private HouseRepository houses;
    @Autowired private HouseMemberRepository members;
    @Autowired private MapRepository maps;
    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;
    @Autowired private PlatformTransactionManager txManager;

    @MockitoBean private MqttWire wire;
    @MockitoBean private MediaUploadRecovery uploadRecovery;
    @MockitoBean private MapStorage storage;

    private Long ownerId;
    private Long memberId;
    private Long outsiderId;
    private Long houseId;
    private Long otherHouseId;
    private Long mapId;
    private Long otherMapId;

    @BeforeEach
    void setUp() {
        new TransactionTemplate(txManager).executeWithoutResult(status -> {
            ownerId = createAccount("owner");
            memberId = createAccount("member");
            outsiderId = createAccount("outsider");

            House house = new House();
            house.setOwnerAccount(accounts.findById(ownerId).orElseThrow());
            house.setHouseName("Test House " + UUID.randomUUID());
            house.setStatus("ACTIVE");
            house = houses.saveAndFlush(house);
            houseId = house.getHouseId();

            joinHouse(house, ownerId, MemberRole.OWNER);
            joinHouse(house, memberId, MemberRole.MEMBER);

            RobotMap map = createMap(house, "floor1");
            mapId = map.getMapId();

            House otherHouse = new House();
            otherHouse.setOwnerAccount(accounts.findById(outsiderId).orElseThrow());
            otherHouse.setHouseName("Other House " + UUID.randomUUID());
            otherHouse.setStatus("ACTIVE");
            otherHouse = houses.saveAndFlush(otherHouse);
            otherHouseId = otherHouse.getHouseId();
            joinHouse(otherHouse, outsiderId, MemberRole.OWNER);

            otherMapId = createMap(otherHouse, "other_floor").getMapId();
        });
    }

    private Long createAccount(String prefix) {
        Account a = new Account();
        a.setEmail(prefix + "-" + UUID.randomUUID() + "@example.com");
        a.setFullName(prefix);
        a.setStatus(AccountStatus.ACTIVE);
        a.setEmailVerifiedAt(Instant.now());
        return accounts.saveAndFlush(a).getAccountId();
    }

    private void joinHouse(House house, Long accountId, MemberRole role) {
        HouseMember hm = new HouseMember();
        hm.setHouse(house);
        hm.setAccount(accounts.findById(accountId).orElseThrow());
        hm.setRole(role);
        hm.setStatus(MemberStatus.ACTIVE);
        hm.setDisplayName(role.name());
        members.saveAndFlush(hm);
    }

    private RobotMap createMap(House house, String key) {
        RobotMap m = new RobotMap();
        m.setHouse(house);
        m.setMapName("Map " + key);
        m.setStatus("READY");
        m.setRobotMapKey(key + "_" + UUID.randomUUID());
        m.setFrameId("map");
        m.setResolution(new BigDecimal("0.05"));
        m.setOriginX(BigDecimal.ZERO);
        m.setOriginY(BigDecimal.ZERO);
        m.setOriginYaw(BigDecimal.ZERO);
        m.setWidth(100);
        m.setHeight(120);
        m.setBundleKey(UUID.randomUUID().toString());
        return maps.saveAndFlush(m);
    }

    private ResultActions asUser(Long accountId, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req) throws Exception {
        return mvc.perform(req.with(jwt().jwt(j -> j.subject(accountId.toString()))));
    }

    private String blueprintPath() {
        return "/api/houses/" + houseId + "/maps/" + mapId + "/blueprint";
    }

    @Test
    void draftApplyAndRestoreLifecycleWorksAndKeepsHistory() throws Exception {
        asUser(memberId, get(blueprintPath()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.mapId").value(mapId))
            .andExpect(jsonPath("$.data.blueprintJson").doesNotExist());

        String v1Doc = "{\"version\":1,\"rooms\":[{\"id\":\"r1\",\"name\":\"Lễ tân\"}]}";
        String draftBody = json.writeValueAsString(java.util.Map.of(
            "blueprintJson", v1Doc,
            "status", "DRAFT",
            "title", "Nháp đầu tiên"
        ));

        ResultActions afterDraft = asUser(ownerId, put(blueprintPath())
            .contentType(MediaType.APPLICATION_JSON)
            .content(draftBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.blueprintJson").doesNotExist())
            .andExpect(jsonPath("$.data.draftStatus").value("DRAFT"));

        JsonNode draftData = json.readTree(afterDraft.andReturn().getResponse().getContentAsString()).path("data");
        long v1Id = draftData.path("latestVersionId").asLong();
        assertThat(json.readTree(draftData.path("draftBlueprintJson").asText()).path("rooms").get(0).path("name").asText())
            .isEqualTo("Lễ tân");

        String v2Doc = "{\"version\":1,\"rooms\":[{\"id\":\"r2\",\"name\":\"Phòng họp\"}]}";
        String applyBody = json.writeValueAsString(java.util.Map.of(
            "blueprintJson", v2Doc,
            "status", "APPLIED",
            "title", "Bản chính thức"
        ));

        asUser(ownerId, put(blueprintPath())
            .contentType(MediaType.APPLICATION_JSON)
            .content(applyBody))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.draftStatus").value("APPLIED"));

        ResultActions getApplied = asUser(memberId, get(blueprintPath())).andExpect(status().isOk());
        JsonNode appliedData = json.readTree(getApplied.andReturn().getResponse().getContentAsString()).path("data");
        assertThat(json.readTree(appliedData.path("blueprintJson").asText()).path("rooms").get(0).path("name").asText())
            .isEqualTo("Phòng họp");

        ResultActions versionsRes = asUser(memberId, get(blueprintPath() + "/versions")).andExpect(status().isOk());
        JsonNode versions = json.readTree(versionsRes.andReturn().getResponse().getContentAsString()).path("data");
        assertThat(versions.size()).isEqualTo(2);
        assertThat(versions.get(0).path("versionNo").asInt()).isEqualTo(2);
        assertThat(versions.get(0).path("currentApplied").asBoolean()).isTrue();
        assertThat(versions.get(1).path("versionNo").asInt()).isEqualTo(1);
        assertThat(versions.get(1).path("currentApplied").asBoolean()).isFalse();

        ResultActions restoredRes = asUser(ownerId, post(blueprintPath() + "/versions/" + v1Id + "/restore"))
            .andExpect(status().isOk());
        JsonNode restoredData = json.readTree(restoredRes.andReturn().getResponse().getContentAsString()).path("data");
        assertThat(json.readTree(restoredData.path("blueprintJson").asText()).path("rooms").get(0).path("name").asText())
            .isEqualTo("Lễ tân");

        ResultActions versionsAfterRestore = asUser(memberId, get(blueprintPath() + "/versions")).andExpect(status().isOk());
        JsonNode vList = json.readTree(versionsAfterRestore.andReturn().getResponse().getContentAsString()).path("data");
        assertThat(vList.size()).isEqualTo(3);
        assertThat(vList.get(0).path("currentApplied").asBoolean()).isTrue();
        assertThat(vList.get(0).path("title").asText()).contains("Khôi phục từ v1");
    }

    @Test
    void enforcesAuthorizationAndValidationAndMapScope() throws Exception {
        String validBody = "{\"blueprintJson\":\"{\\\"version\\\":1}\",\"status\":\"APPLIED\"}";

        asUser(memberId, put(blueprintPath()).contentType(MediaType.APPLICATION_JSON).content(validBody))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));

        asUser(outsiderId, get(blueprintPath()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("HOUSE_ACCESS_DENIED"));

        asUser(ownerId, get("/api/houses/" + houseId + "/maps/" + otherMapId + "/blueprint"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("MAP_NOT_FOUND"));

        asUser(ownerId, put(blueprintPath())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"blueprintJson\":\"[1,2,3]\",\"status\":\"APPLIED\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        asUser(ownerId, put(blueprintPath())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"blueprintJson\":\"{}\",\"status\":\"UNKNOWN\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
}
