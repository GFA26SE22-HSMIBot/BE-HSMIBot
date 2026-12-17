package com.hsmibot.house;

import com.hsmibot.account.entity.Account;
import com.hsmibot.account.entity.AccountStatus;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.service.JwtService;
import com.hsmibot.house.dto.HouseDtos.HouseWrite;
import com.hsmibot.house.dto.HouseDtos.InviteWrite;
import com.hsmibot.house.dto.HouseDtos.MemberWrite;
import com.hsmibot.house.service.HouseService;
import com.hsmibot.house.service.InvitationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import com.hsmibot.auth.service.EmailService;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class HouseNavigationSpeedIntegrationTest {
    @Autowired HouseService houses;
    @Autowired InvitationService invitations;
    @Autowired AccountRepository accounts;
    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    @MockitoBean EmailService mail;

    Long owner, member, houseId;

    @BeforeEach
    void setup() {
        owner = account();
        member = account();
        houseId = houses.create(owner, new HouseWrite("Nhà tốc độ", null, null)).house().houseId();
        Long memberId = houses.add(owner, houseId, new MemberWrite("Thành viên")).houseMemberId();
        invitations.accept(member, invitations.create(owner, houseId,
                new InviteWrite(accounts.findById(member).orElseThrow().getEmail(), memberId)).invitationId());
    }

    Long account() {
        var a = new Account();
        a.setEmail(UUID.randomUUID() + "@example.com");
        a.setFullName("Test User");
        a.setStatus(AccountStatus.ACTIVE);
        a.setEmailVerifiedAt(Instant.now());
        a.setPasswordHash("fixture");
        a.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        a.setUpdatedAt(a.getCreatedAt());
        return accounts.saveAndFlush(a).getAccountId();
    }

    String bearer(Long id) {
        return "Bearer " + jwt.issue(id);
    }

    @Test
    void getReturnsDefaultsUntilOwnerSaves() throws Exception {
        mvc.perform(get("/api/houses/" + houseId + "/navigation-speed").header("Authorization", bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.normalMaxLinear").value(0.20))
                .andExpect(jsonPath("$.data.normalMaxAngular").value(0.50))
                .andExpect(jsonPath("$.data.restrictedMaxLinear").value(0.15))
                .andExpect(jsonPath("$.data.restrictedMaxAngular").value(0.50));
        mvc.perform(get("/api/houses/" + houseId + "/navigation-speed").header("Authorization", bearer(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.restrictedMaxLinear").value(0.15));
    }

    @Test
    void ownerCanSaveAndMemberCannotWrite() throws Exception {
        String body = """
                {"normalMaxLinear":0.18,"normalMaxAngular":0.40,"restrictedMaxLinear":0.10,"restrictedMaxAngular":0.30}
                """;
        mvc.perform(put("/api/houses/" + houseId + "/navigation-speed").header("Authorization", bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.normalMaxLinear").value(0.18))
                .andExpect(jsonPath("$.data.restrictedMaxAngular").value(0.30));
        mvc.perform(get("/api/houses/" + houseId + "/navigation-speed").header("Authorization", bearer(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.normalMaxAngular").value(0.40));
        mvc.perform(put("/api/houses/" + houseId + "/navigation-speed").header("Authorization", bearer(member))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));
    }

    @Test
    void rejectsOutOfRangeAndRestrictedAboveNormal() throws Exception {
        mvc.perform(put("/api/houses/" + houseId + "/navigation-speed").header("Authorization", bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"normalMaxLinear\":0.26,\"normalMaxAngular\":0.50,\"restrictedMaxLinear\":0.15,\"restrictedMaxAngular\":0.50}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/houses/" + houseId + "/navigation-speed").header("Authorization", bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"normalMaxLinear\":0.12,\"normalMaxAngular\":0.40,\"restrictedMaxLinear\":0.15,\"restrictedMaxAngular\":0.30}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_NAVIGATION_SPEED"));
        mvc.perform(put("/api/houses/" + houseId + "/navigation-speed").header("Authorization", bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"normalMaxLinear\":0.18,\"normalMaxAngular\":0.30,\"restrictedMaxLinear\":0.10,\"restrictedMaxAngular\":0.40}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_NAVIGATION_SPEED"));
    }
}
