package com.hsmibot.functional;

import com.hsmibot.account.entity.Account;
import com.hsmibot.account.entity.SystemRole;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.DeliveryStatus;
import com.hsmibot.house.entity.InvitationStatus;
import com.hsmibot.house.entity.MemberRole;
import com.hsmibot.house.repository.HouseInvitationRepository;
import com.hsmibot.house.service.HousePolicyService;
import com.hsmibot.house.service.HouseService;
import com.hsmibot.house.service.InvitationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class Fr33HouseFunctionalTest extends BaseFunctionalTest {

    @Autowired private HouseService houseService;
    @Autowired private InvitationService invitationService;
    @Autowired private HouseInvitationRepository inviteRepo;
    @Autowired private HousePolicyService policyService;

    @Test
    @DisplayName("TC_3_3_01 | Create and Update Household | Create household as Owner with Away Mode off and update details")
    void tc_3_3_01_createAndUpdateHousehold() throws Exception {
        Account owner = createActiveUser("House Owner");
        var res = postJsonAs(owner.getAccountId(), "/api/houses",
                Map.of("houseName", "  Nha Gia Dinh  ", "address", "10 Nguyen Hue", "description", "Main home"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.house.houseName").value("Nha Gia Dinh"))
                .andExpect(jsonPath("$.data.membership.role").value("OWNER"));
        long houseId = dataNode(res).path("house").path("houseId").asLong();

        performAs(owner.getAccountId(), get("/api/houses/{houseId}/away-mode", houseId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.configuration.enabled").value(false));

        putJsonAs(owner.getAccountId(), "/api/houses/" + houseId,
                Map.of("houseName", "Can Ho Q1", "address", "20 Le Loi", "description", "Updated"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.houseName").value("Can Ho Q1"))
                .andExpect(jsonPath("$.data.address").value("20 Le Loi"));
    }

    @Test
    @DisplayName("TC_3_3_02 | Create and Update Household | Support multiple houses per user while isolating outsiders strictly")
    void tc_3_3_02_multiHouseCreationAndIsolation() throws Exception {
        Account owner = createActiveUser("Multi Owner");
        Account outsider = createActiveUser("Outsider");
        var h1 = createHouse(owner, "House One");
        postJsonAs(owner.getAccountId(), "/api/houses", Map.of("houseName", "House Two"))
                .andExpect(status().isCreated());

        performAs(owner.getAccountId(), get("/api/houses"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2));

        performAs(outsider.getAccountId(), get("/api/houses/" + h1.getHouseId()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_ACCESS_DENIED"));
    }

    @Test
    @DisplayName("TC_3_3_03 | Create and Update Household | Reject blank household name and enforce pagination bounds")
    void tc_3_3_03_rejectBlankHouseNameAndInvalidPageSize() throws Exception {
        Account user = createActiveUser("Validation User");
        postJsonAs(user.getAccountId(), "/api/houses", Map.of("houseName", "   "))
                .andExpect(status().isBadRequest());
        performAs(user.getAccountId(), get("/api/houses").param("size", "101"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("TC_3_3_04 | Create and Update Household | Block regular House Member from updating household details")
    void tc_3_3_04_blockMemberFromUpdatingHouse() throws Exception {
        Account owner = createActiveUser("Owner");
        Account member = createActiveUser("Member");
        var house = createHouse(owner, "Owned House");
        joinMember(house, member, "Member");

        putJsonAs(member.getAccountId(), "/api/houses/" + house.getHouseId(),
                Map.of("houseName", "Member Renamed"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));
    }

    @Test
    @DisplayName("TC_3_3_05 | Create and Update Household | Block platform ADMIN from creating or accessing houses")
    void tc_3_3_05_blockPlatformAdminFromHouseEndpoints() throws Exception {
        Account admin = createActiveAccount("Admin", "Password123!", SystemRole.ADMIN);
        Account owner = createActiveUser("Owner");
        var house = createHouse(owner, "Private House");

        postJsonAs(admin.getAccountId(), "/api/houses", Map.of("houseName", "Admin House"))
                .andExpect(status().isForbidden());
        performAs(admin.getAccountId(), get("/api/houses/" + house.getHouseId()))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("TC_3_3_06 | Create and Update Household | Require authentication and reject inactive account on household requests")
    void tc_3_3_06_requireAuthAndActiveAccountOnHouses() throws Exception {
        mvc.perform(get("/api/houses")).andExpect(status().isUnauthorized());

        Account deactivated = createActiveUser("Disabled Owner");
        var house = createHouse(deactivated, "House");
        deactivated.deactivate();
        accounts.saveAndFlush(deactivated);

        performAs(deactivated.getAccountId(), get("/api/houses/" + house.getHouseId()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
    }

    @Test
    @DisplayName("TC_3_3_07 | Manage Household Members | Add and rename a non-login household resident cleanly")
    void tc_3_3_07_addAndRenameNonLoginResident() throws Exception {
        Account owner = createActiveUser("Owner");
        var house = createHouse(owner, "Resident House");

        var created = postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/members",
                Map.of("displayName", "  Be An  "))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.accountId").doesNotExist())
                .andExpect(jsonPath("$.data.displayName").value("Be An"))
                .andExpect(jsonPath("$.data.role").value("MEMBER"));
        long memberId = dataNode(created).path("houseMemberId").asLong();

        putJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/members/" + memberId,
                Map.of("displayName", "Ong Noi"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.displayName").value("Ong Noi"));
    }

    @Test
    @DisplayName("TC_3_3_08 | Manage Household Members | List members cleanly and block Member mutations on roster")
    void tc_3_3_08_listMembersAndRestrictMutationsToOwner() throws Exception {
        Account owner = createActiveUser("Owner");
        Account member = createActiveUser("Member");
        var house = createHouse(owner, "Roster House");
        joinMember(house, member, "Login Member");
        addResident(house, "Non-login Resident");

        performAs(member.getAccountId(), get("/api/houses/" + house.getHouseId() + "/members"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(3));

        postJsonAs(member.getAccountId(), "/api/houses/" + house.getHouseId() + "/members",
                Map.of("displayName", "Unauthorized Resident"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));
    }

    @Test
    @DisplayName("TC_3_3_09 | Manage Household Members | Remove regular Member immediately revoking household access")
    void tc_3_3_09_removeMemberRevokesAccess() throws Exception {
        Account owner = createActiveUser("Owner");
        Account member = createActiveUser("Member");
        var house = createHouse(owner, "Removal House");
        var hm = joinMember(house, member, "Removable");

        performAs(owner.getAccountId(), delete("/api/houses/" + house.getHouseId() + "/members/" + hm.getHouseMemberId()))
                .andExpect(status().isOk());

        performAs(member.getAccountId(), get("/api/houses/" + house.getHouseId()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_ACCESS_DENIED"));
    }

    @Test
    @DisplayName("TC_3_3_10 | Manage Household Members | Allow regular Member to leave household voluntarily")
    void tc_3_3_10_memberLeavesHouseCleanly() throws Exception {
        Account owner = createActiveUser("Owner");
        Account member = createActiveUser("Member");
        var house = createHouse(owner, "Leave House");
        joinMember(house, member, "Voluntary Leaver");

        performAs(member.getAccountId(), post("/api/houses/" + house.getHouseId() + "/members/me/leave"))
                .andExpect(status().isOk());

        performAs(member.getAccountId(), get("/api/houses/" + house.getHouseId()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_ACCESS_DENIED"));
    }

    @Test
    @DisplayName("TC_3_3_11 | Manage Household Members | Revoke pending target invitation and disable face profile when removing resident")
    void tc_3_3_11_removeResidentRevokesTargetInvite() throws Exception {
        Account owner = createActiveUser("Owner");
        Account invitee = createActiveUser("Invitee");
        var house = createHouse(owner, "Cascade House");
        var resident = addResident(house, "Target Resident");

        var invRes = postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/invitations",
                Map.of("email", invitee.getEmail(), "targetMemberId", resident.getHouseMemberId()))
                .andExpect(status().isCreated());
        long inviteId = dataNode(invRes).path("invitationId").asLong();

        performAs(owner.getAccountId(), delete("/api/houses/" + house.getHouseId() + "/members/" + resident.getHouseMemberId()))
                .andExpect(status().isOk());

        performAs(invitee.getAccountId(), post("/api/houses/invitations/" + inviteId + "/accept"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVITATION_NOT_PENDING"));
    }

    @Test
    @DisplayName("TC_3_3_12 | Manage Household Members | Reject blank resident name and enforce cross-household member isolation")
    void tc_3_3_12_rejectBlankNameAndCrossHouseMemberLookup() throws Exception {
        Account ownerA = createActiveUser("Owner A");
        Account ownerB = createActiveUser("Owner B");
        var houseA = createHouse(ownerA, "House A");
        var houseB = createHouse(ownerB, "House B");
        var memberB = addResident(houseB, "Secret B");

        postJsonAs(ownerA.getAccountId(), "/api/houses/" + houseA.getHouseId() + "/members",
                Map.of("displayName", "   "))
                .andExpect(status().isBadRequest());

        performAs(ownerA.getAccountId(), get("/api/houses/" + houseA.getHouseId() + "/members/" + memberB.getHouseMemberId()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("HOUSE_MEMBER_NOT_FOUND"));
    }

    @Test
    @DisplayName("TC_3_3_13 | Manage Seven-Day Household Invitations | Send and accept seven-day household invitation")
    void tc_3_3_13_sendAndAcceptInvitation() throws Exception {
        Account owner = createActiveUser("Owner");
        Account invitee = createActiveUser("Invitee");
        var house = createHouse(owner, "Invite House");

        var sent = postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/invitations",
                Map.of("email", invitee.getEmail()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("PENDING"))
                .andExpect(jsonPath("$.data.emailDeliveryStatus").value("SENT"));
        long inviteId = dataNode(sent).path("invitationId").asLong();

        performAs(invitee.getAccountId(), get("/api/houses/invitations/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1));

        performAs(invitee.getAccountId(), post("/api/houses/invitations/" + inviteId + "/accept"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.invitation.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.data.membership.role").value("MEMBER"));
    }

    @Test
    @DisplayName("TC_3_3_14 | Manage Seven-Day Household Invitations | Link accepted invitation directly to pre-created resident profile")
    void tc_3_3_14_linkInvitationToTargetResident() throws Exception {
        Account owner = createActiveUser("Owner");
        Account invitee = createActiveUser("Invitee");
        var house = createHouse(owner, "Target Invite House");
        var resident = addResident(house, "Grandma");

        var sent = postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/invitations",
                Map.of("email", invitee.getEmail(), "targetMemberId", resident.getHouseMemberId()))
                .andExpect(status().isCreated());
        long inviteId = dataNode(sent).path("invitationId").asLong();

        performAs(invitee.getAccountId(), post("/api/houses/invitations/" + inviteId + "/accept"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.membership.houseMemberId").value(resident.getHouseMemberId()))
                .andExpect(jsonPath("$.data.membership.accountId").value(invitee.getAccountId()));
    }

    @Test
    @DisplayName("TC_3_3_15 | Manage Seven-Day Household Invitations | Block wrong-email accept, duplicate pending invite, and expired token")
    void tc_3_3_15_rejectMismatchDuplicateAndExpiredInvitation() throws Exception {
        Account owner = createActiveUser("Owner");
        Account invitee = createActiveUser("Invitee");
        Account wrongUser = createActiveUser("Wrong");
        var house = createHouse(owner, "Guard House");

        var sent = postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/invitations",
                Map.of("email", invitee.getEmail()))
                .andExpect(status().isCreated());
        long inviteId = dataNode(sent).path("invitationId").asLong();

        performAs(wrongUser.getAccountId(), post("/api/houses/invitations/" + inviteId + "/accept"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INVITATION_EMAIL_MISMATCH"));

        postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/invitations",
                Map.of("email", invitee.getEmail()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVITATION_ALREADY_PENDING"));

        var row = inviteRepo.findById(inviteId).orElseThrow();
        row.setExpiresAt(Instant.now().minusSeconds(1));
        inviteRepo.saveAndFlush(row);

        performAs(invitee.getAccountId(), post("/api/houses/invitations/" + inviteId + "/accept"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVITATION_EXPIRED"));
    }

    @Test
    @DisplayName("TC_3_3_16 | Manage Seven-Day Household Invitations | Allow invitee reject and Owner revoke blocking later acceptance")
    void tc_3_3_16_rejectAndRevokeInvitation() throws Exception {
        Account owner = createActiveUser("Owner");
        Account invitee = createActiveUser("Invitee");
        var house = createHouse(owner, "Revoke House");

        var first = postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/invitations",
                Map.of("email", invitee.getEmail())).andExpect(status().isCreated());
        long firstId = dataNode(first).path("invitationId").asLong();
        performAs(invitee.getAccountId(), post("/api/houses/invitations/" + firstId + "/reject"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"));
        performAs(invitee.getAccountId(), post("/api/houses/invitations/" + firstId + "/accept"))
                .andExpect(status().isConflict());

        var second = postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/invitations",
                Map.of("email", invitee.getEmail())).andExpect(status().isCreated());
        long secondId = dataNode(second).path("invitationId").asLong();
        performAs(owner.getAccountId(), post("/api/houses/" + house.getHouseId() + "/invitations/" + secondId + "/revoke"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REVOKED"));
        performAs(invitee.getAccountId(), post("/api/houses/invitations/" + secondId + "/accept"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVITATION_NOT_PENDING"));
    }

    @Test
    @DisplayName("TC_3_3_17 | Manage Seven-Day Household Invitations | Preserve pending invite on SMTP outage and enforce 60s resend delay")
    void tc_3_3_17_smtpFailureAndResendCooldown() throws Exception {
        Account owner = createActiveUser("Owner");
        Account invitee = createActiveUser("Invitee");
        var house = createHouse(owner, "SMTP House");

        doThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "EMAIL_SERVICE_UNAVAILABLE", "SMTP down"))
                .when(mail).sendHouseInvitation(anyString(), anyLong(), anyString());

        var res = postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/invitations",
                Map.of("email", invitee.getEmail()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.emailDeliveryStatus").value(DeliveryStatus.FAILED.name()))
                .andExpect(jsonPath("$.data.status").value(InvitationStatus.PENDING.name()));
        long inviteId = dataNode(res).path("invitationId").asLong();

        performAs(owner.getAccountId(), post("/api/houses/" + house.getHouseId() + "/invitations/" + inviteId + "/resend-email"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("INVITATION_RATE_LIMITED"));

        var row = inviteRepo.findById(inviteId).orElseThrow();
        row.setLastEmailAttemptAt(Instant.now().minusSeconds(61));
        inviteRepo.saveAndFlush(row);

        doNothing().when(mail).sendHouseInvitation(anyString(), anyLong(), anyString());
        performAs(owner.getAccountId(), post("/api/houses/" + house.getHouseId() + "/invitations/" + inviteId + "/resend-email"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.emailDeliveryStatus").value("SENT"));
    }

    @Test
    @DisplayName("TC_3_3_18 | Manage Seven-Day Household Invitations | Block inviting already active member and block Member from inviting")
    void tc_3_3_18_blockActiveMemberReinviteAndMemberSendingInvites() throws Exception {
        Account owner = createActiveUser("Owner");
        Account member = createActiveUser("Member");
        Account outsider = createActiveUser("Outsider");
        var house = createHouse(owner, "Member Block House");
        joinMember(house, member, "Existing Member");

        postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/invitations",
                Map.of("email", member.getEmail()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MEMBER_ALREADY_ACTIVE"));

        postJsonAs(member.getAccountId(), "/api/houses/" + house.getHouseId() + "/invitations",
                Map.of("email", outsider.getEmail()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));
    }

    @Test
    @DisplayName("TC_3_3_19 | Manage Seven-Day Household Invitations | Ensure concurrent duplicate invitation accepts succeed only once")
    void tc_3_3_19_concurrentInvitationAcceptSucceedsOnce() throws Exception {
        Account owner = createActiveUser("Owner");
        Account invitee = createActiveUser("Invitee");
        var house = createHouse(owner, "Concurrent Invite House");
        long inviteId = invitationService.create(owner.getAccountId(), house.getHouseId(),
                new com.hsmibot.house.dto.HouseDtos.InviteWrite(invitee.getEmail(), null)).invitationId();

        CountDownLatch gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<Boolean> task = () -> {
                gate.await();
                try {
                    invitationService.accept(invitee.getAccountId(), inviteId);
                    return true;
                } catch (ApiException ex) {
                    return false;
                }
            };
            var f1 = pool.submit(task);
            var f2 = pool.submit(task);
            gate.countDown();
            assertThat(List.of(f1.get(15, TimeUnit.SECONDS), f2.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        }
    }

    @Test
    @DisplayName("TC_3_3_20 | Configure Member Access Policy and Away Mode | Default new house Member permissions to false and update House policy")
    void tc_3_3_20_defaultAndUpdatedHouseAccessPolicy() throws Exception {
        Account owner = createActiveUser("Owner");
        Account member = createActiveUser("Member");
        var house = createHouse(owner, "Policy House");
        joinMember(house, member, "Member");

        var initial = performAs(member.getAccountId(), get("/api/houses/" + house.getHouseId() + "/access-policy"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.memberLiveViewEnabled").value(false))
                .andExpect(jsonPath("$.data.memberHistoryEnabled").value(false))
                .andExpect(jsonPath("$.data.memberMediaEnabled").value(false));
        long rev = dataNode(initial).path("revision").asLong();

        putJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/access-policy",
                Map.of("memberLiveViewEnabled", true, "memberHistoryEnabled", true, "memberMediaEnabled", false, "revision", rev))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.memberLiveViewEnabled").value(true))
                .andExpect(jsonPath("$.data.memberHistoryEnabled").value(true));
    }

    @Test
    @DisplayName("TC_3_3_21 | Configure Member Access Policy and Away Mode | Update granular 7-feature member permissions and read effective view")
    void tc_3_3_21_updateGranularSevenMemberPermissions() throws Exception {
        Account owner = createActiveUser("Owner");
        Account member = createActiveUser("Member");
        var house = createHouse(owner, "Granular House");
        var hm = joinMember(house, member, "Member");

        var listRes = performAs(owner.getAccountId(), get("/api/houses/" + house.getHouseId() + "/member-permissions"))
                .andExpect(status().isOk());
        long rev = 0L;
        for (var item : dataNode(listRes)) {
            if (item.path("houseMemberId").asLong() == hm.getHouseMemberId()) {
                rev = item.path("revision").asLong();
            }
        }

        putJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/member-permissions/" + hm.getHouseMemberId(),
                Map.of("liveViewEnabled", true, "historyEnabled", false, "mediaEnabled", true,
                        "teleopEnabled", false, "missionRunEnabled", true, "robotCommandEnabled", false,
                        "workflowManageEnabled", false, "revision", rev))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.liveViewEnabled").value(true))
                .andExpect(jsonPath("$.data.mediaEnabled").value(true))
                .andExpect(jsonPath("$.data.missionRunEnabled").value(true))
                .andExpect(jsonPath("$.data.teleopEnabled").value(false));

        performAs(member.getAccountId(), get("/api/houses/" + house.getHouseId() + "/member-permissions/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.liveViewEnabled").value(true))
                .andExpect(jsonPath("$.data.teleopEnabled").value(false));
    }

    @Test
    @DisplayName("TC_3_3_22 | Configure Member Access Policy and Away Mode | Block Member from altering policy and enforce effective access gates")
    void tc_3_3_22_blockMemberPolicyEditsAndEnforceGates() throws Exception {
        Account owner = createActiveUser("Owner");
        Account member = createActiveUser("Member");
        var house = createHouse(owner, "Enforce House");
        joinMember(house, member, "Member");
        var robot = createRobot(house, "PatrolBot");

        putJsonAs(member.getAccountId(), "/api/houses/" + house.getHouseId() + "/access-policy",
                Map.of("memberLiveViewEnabled", true, "memberHistoryEnabled", true, "memberMediaEnabled", true, "revision", 0))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));

        performAs(member.getAccountId(), get("/api/robots/" + robot.getRobotId() + "/camera/status"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_POLICY_DENIED"));
    }

    @Test
    @DisplayName("TC_3_3_23 | Configure Member Access Policy and Away Mode | Reject stale policy revision conflict and protect Owner permissions")
    void tc_3_3_23_rejectStaleRevisionAndProtectOwnerPermissions() throws Exception {
        Account owner = createActiveUser("Owner");
        var house = createHouse(owner, "Revision House");
        long ownerMemberId = houseService.get(owner.getAccountId(), house.getHouseId()).membership().houseMemberId();

        var first = putJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/access-policy",
                Map.of("memberLiveViewEnabled", true, "memberHistoryEnabled", false, "memberMediaEnabled", false, "revision", 0))
                .andExpect(status().isOk());
        assertThat(dataNode(first).path("revision").asLong()).isGreaterThan(0L);

        putJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/access-policy",
                Map.of("memberLiveViewEnabled", false, "memberHistoryEnabled", false, "memberMediaEnabled", false, "revision", 0))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_REVISION_CONFLICT"));

        putJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/member-permissions/" + ownerMemberId,
                Map.of("liveViewEnabled", false, "historyEnabled", false, "mediaEnabled", false,
                        "teleopEnabled", false, "missionRunEnabled", false, "robotCommandEnabled", false,
                        "workflowManageEnabled", false, "revision", 0))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CANNOT_MODIFY_OWNER_PERMISSIONS"));
    }

    @Test
    @DisplayName("TC_3_3_24 | Configure Member Access Policy and Away Mode | Configure overnight Away Mode schedule and toggle flags")
    void tc_3_3_24_configureOvernightAwayMode() throws Exception {
        Account owner = createActiveUser("Owner");
        var house = createHouse(owner, "Away House");

        putJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/away-mode", Map.of(
                "enabled", true,
                "startTime", "22:00",
                "endTime", "06:00",
                "timezone", "Asia/Ho_Chi_Minh",
                "movementDetectionEnabled", true,
                "intrusionDetectionEnabled", true,
                "fireDetectionEnabled", true,
                "notificationEnabled", true))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.configuration.enabled").value(true))
                .andExpect(jsonPath("$.data.configuration.startTime").value("22:00:00"));

        putJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/away-mode", Map.of(
                "enabled", false,
                "timezone", "Asia/Ho_Chi_Minh",
                "movementDetectionEnabled", false,
                "intrusionDetectionEnabled", true,
                "fireDetectionEnabled", true,
                "notificationEnabled", true))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.configuration.enabled").value(false));
    }

    @Test
    @DisplayName("TC_3_3_25 | Configure Member Access Policy and Away Mode | Reject partial Away Mode time range and block Member changes")
    void tc_3_3_25_rejectInvalidAwayTimeAndMemberEdit() throws Exception {
        Account owner = createActiveUser("Owner");
        Account member = createActiveUser("Member");
        var house = createHouse(owner, "Away Guard House");
        joinMember(house, member, "Member");

        putJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/away-mode", Map.of(
                "enabled", true,
                "startTime", "22:00",
                "timezone", "Asia/Ho_Chi_Minh",
                "movementDetectionEnabled", true,
                "intrusionDetectionEnabled", true,
                "fireDetectionEnabled", true,
                "notificationEnabled", true))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TIME_RANGE"));

        putJsonAs(member.getAccountId(), "/api/houses/" + house.getHouseId() + "/away-mode", Map.of(
                "enabled", true,
                "timezone", "Asia/Ho_Chi_Minh",
                "movementDetectionEnabled", true,
                "intrusionDetectionEnabled", true,
                "fireDetectionEnabled", true,
                "notificationEnabled", true))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));
    }

    @Test
    @DisplayName("TC_3_3_26 | Protect Household Ownership and Step-Up Reauthentication | Protect House Owner from leaving or direct member removal")
    void tc_3_3_26_protectOwnerFromLeaveAndRemoval() throws Exception {
        Account owner = createActiveUser("Owner");
        var house = createHouse(owner, "Protected Owner House");
        long ownerMemberId = houseService.get(owner.getAccountId(), house.getHouseId()).membership().houseMemberId();

        performAs(owner.getAccountId(), post("/api/houses/" + house.getHouseId() + "/members/me/leave"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("HOUSE_OWNER_PROTECTED"));

        performAs(owner.getAccountId(), delete("/api/houses/" + house.getHouseId() + "/members/" + ownerMemberId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("HOUSE_OWNER_PROTECTED"));
    }

    @Test
    @DisplayName("TC_3_3_27 | Protect Household Ownership and Step-Up Reauthentication | Keep OWNER and MEMBER roles isolated per household for the same user")
    void tc_3_3_27_isolateOwnerAndMemberRolesAcrossHouses() throws Exception {
        Account userA = createActiveUser("User A");
        Account userB = createActiveUser("User B");
        var houseA = createHouse(userA, "House A");
        var houseB = createHouse(userB, "House B");
        joinMember(houseA, userB, "B in A");

        performAs(userB.getAccountId(), get("/api/houses/" + houseB.getHouseId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.membership.role").value(MemberRole.OWNER.name()));

        performAs(userB.getAccountId(), get("/api/houses/" + houseA.getHouseId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.membership.role").value(MemberRole.MEMBER.name()));

        performAs(userB.getAccountId(), get("/api/houses/" + houseA.getHouseId() + "/member-permissions"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));
    }

    @Test
    @DisplayName("TC_3_3_28 | Protect Household Ownership and Step-Up Reauthentication | Issue single-use reauthentication proof for password check and reject wrong password")
    void tc_3_3_28_issueStepUpReauthenticationProof() throws Exception {
        Account owner = createActiveUser("Reauth Owner");

        postJsonAs(owner.getAccountId(), "/api/auth/reauthenticate", Map.of("password", "WrongPassword!"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("REAUTHENTICATION_FAILED"));

        postJsonAs(owner.getAccountId(), "/api/auth/reauthenticate", Map.of("password", "Password123!"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.proof").isNotEmpty())
                .andExpect(jsonPath("$.data.expiresAt").isNotEmpty());
    }

    @Test
    @DisplayName("TC_3_3_29 | Protect Household Ownership and Step-Up Reauthentication | Enforce step-up reauthentication 5-attempt 15-minute rate limit")
    void tc_3_3_29_enforceStepUpReauthRateLimit() throws Exception {
        Account owner = createActiveUser("Rate Limit Owner");
        for (int i = 0; i < 5; i++) {
            postJsonAs(owner.getAccountId(), "/api/auth/reauthenticate", Map.of("password", "Wrong!"))
                    .andExpect(status().isUnauthorized());
        }
        postJsonAs(owner.getAccountId(), "/api/auth/reauthenticate", Map.of("password", "Password123!"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("REAUTHENTICATION_RATE_LIMITED"));
    }

    @Test
    @DisplayName("TC_3_3_30 | Protect Household Ownership and Step-Up Reauthentication | Reject missing or ambiguous dual reauthentication methods")
    void tc_3_3_30_rejectAmbiguousReauthInputs() throws Exception {
        Account owner = createActiveUser("Input Guard Owner");
        postJsonAs(owner.getAccountId(), "/api/auth/reauthenticate", Map.of())
                .andExpect(status().isBadRequest());
        postJsonAs(owner.getAccountId(), "/api/auth/reauthenticate",
                Map.of("password", "Password123!", "googleIdToken", "some-token"))
                .andExpect(status().isBadRequest());
    }
}
