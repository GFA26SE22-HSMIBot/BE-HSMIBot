package com.hsmibot.house;

import com.hsmibot.account.entity.Account;
import com.hsmibot.account.entity.AccountStatus;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.alert.repository.AlertRecipientRepository;
import com.hsmibot.alert.service.AlertDistributionService;
import com.hsmibot.auth.service.JwtService;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.conversation.api.AiConversationDtos;
import com.hsmibot.conversation.service.AiConversationService;
import com.hsmibot.house.dto.HouseDtos.HouseWrite;
import com.hsmibot.house.entity.HouseMember;
import com.hsmibot.house.entity.MemberRole;
import com.hsmibot.house.entity.MemberStatus;
import com.hsmibot.house.repository.HouseMemberRepository;
import com.hsmibot.house.repository.HouseRepository;
import com.hsmibot.house.service.HousePolicyService;
import com.hsmibot.house.service.HouseService;
import com.hsmibot.mapping.entity.Endpoint;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.repository.EndpointRepository;
import com.hsmibot.mapping.repository.MapRepository;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.service.MissionService;
import com.hsmibot.navigation.DirectGoalService;
import com.hsmibot.navigation.NavigationDtos.DirectGoalRequest;
import com.hsmibot.robot.api.TeleopRequest;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.robot.service.TeleopService;
import com.hsmibot.schedule.dto.ScheduleDtos;
import com.hsmibot.schedule.service.ScheduleService;
import com.hsmibot.voice.api.VoiceCommandDtos;
import com.hsmibot.voice.service.VoiceCommandService;
import com.hsmibot.workflow.dto.WorkflowDtos.WorkflowWrite;
import com.hsmibot.workflow.entity.DefinitionStatus;
import com.hsmibot.workflow.entity.TaskStep;
import com.hsmibot.workflow.entity.Workflow;
import com.hsmibot.workflow.entity.WorkflowStatus;
import com.hsmibot.workflow.entity.WorkflowTask;
import com.hsmibot.workflow.repository.TaskStepRepository;
import com.hsmibot.workflow.repository.WorkflowRepository;
import com.hsmibot.workflow.repository.WorkflowTaskRepository;
import com.hsmibot.workflow.service.WorkflowService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"app.robot.mqtt.enabled=false", "app.schedule.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class HouseMemberPermissionIntegrationTest {
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    org.springframework.messaging.simp.SimpMessagingTemplate broker;
    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @Autowired JwtService jwt;
    @Autowired AccountRepository accounts;
    @Autowired HouseService houses;
    @Autowired HouseRepository houseRepo;
    @Autowired HouseMemberRepository members;
    @Autowired HousePolicyService policies;
    @Autowired RobotRepository robots;
    @Autowired MapRepository maps;
    @Autowired EndpointRepository endpoints;
    @Autowired WorkflowRepository workflows;
    @Autowired WorkflowTaskRepository workflowTasks;
    @Autowired TaskStepRepository workflowSteps;
    @Autowired AlertDistributionService alerts;
    @Autowired AlertRecipientRepository alertRecipients;
    @Autowired TeleopService teleop;
    @Autowired MissionService missions;
    @Autowired DirectGoalService directGoals;
    @Autowired VoiceCommandService voice;
    @Autowired AiConversationService conversations;
    @Autowired WorkflowService workflowService;
    @Autowired ScheduleService schedules;

    private Long ownerId, memberAId, memberBId;
    private Long ownerMembershipId, memberAMembershipId, memberBMembershipId;
    private Long houseId, robotId, mapId, activeWorkflowId;
    private Robot robot;

    @Test
    void assistantReportsActivityWithoutRevealingHistoryOrStartingACommand() {
        assertThat(voice.activity(ownerId, houseId, robotId).busy()).isFalse();
        assertThatThrownBy(() -> voice.activity(memberAId, houseId, robotId)).isInstanceOf(ApiException.class);
        var created = missions.create(ownerId, houseId,
                new MissionDtos.Create(robotId, "Owner patrol", "MANUAL", null, null, activeWorkflowId));
        var rev = policies.updateMemberPermissions(ownerId, houseId, memberAMembershipId,
                new HousePolicyService.MemberPermissionUpdate(false, false, false, false, false, true, false, 0)).revision();
        assertThat(voice.activity(memberAId, houseId, robotId)).isEqualTo(new VoiceCommandDtos.Activity(true, null));
        policies.updateMemberPermissions(ownerId, houseId, memberAMembershipId,
                new HousePolicyService.MemberPermissionUpdate(false, true, false, false, false, true, false, rev));
        assertThat(voice.activity(memberAId, houseId, robotId).mission().id()).isEqualTo(created.id());
        assertThat(voice.activity(ownerId, houseId, robotId).mission().status()).isEqualTo("QUEUED");
        assertThatThrownBy(() -> voice.activity(ownerId, houseId, Long.MAX_VALUE)).isInstanceOf(ApiException.class);
    }

    @BeforeEach
    void setup() {
        ownerId = account("Owner");
        memberAId = account("Member A");
        memberBId = account("Member B");

        houseId = houses.create(ownerId, new HouseWrite("Permission House", null, null)).house().houseId();
        var house = houseRepo.findById(houseId).orElseThrow();
        ownerMembershipId = members.findByHouseHouseIdAndAccountAccountId(houseId, ownerId).orElseThrow().getHouseMemberId();
        memberAMembershipId = addMember(houseId, memberAId, "Member A");
        memberBMembershipId = addMember(houseId, memberBId, "Member B");

        var m = new RobotMap();
        m.setHouse(house);
        m.setMapName("Main Map");
        m.setStatus("READY");
        m.setRobotMapKey("map_perm_" + UUID.randomUUID().toString().substring(0, 8));
        m.setFrameId("map");
        m.setResolution(new BigDecimal("0.5"));
        m.setOriginX(new BigDecimal("-2"));
        m.setOriginY(new BigDecimal("-2"));
        m.setWidth(20);
        m.setHeight(20);
        m.setOriginYaw(BigDecimal.ZERO);
        m.setBundleKey(UUID.randomUUID().toString());
        mapId = maps.saveAndFlush(m).getMapId();

        var ep = new Endpoint();
        ep.setMap(m);
        ep.setEndpointKey("EP_HALL");
        ep.setEndpointName("Hall");
        ep.setEndpointType("WAYPOINT");
        ep.setFrameId("map");
        ep.setStatus("ACTIVE");
        ep.setPositionX(new BigDecimal("1.0"));
        ep.setPositionY(new BigDecimal("1.0"));
        ep.setOrientation(BigDecimal.ZERO);
        endpoints.saveAndFlush(ep);

        house.setActiveMapId(mapId);
        houseRepo.saveAndFlush(house);

        robot = new Robot();
        robot.setHouse(house);
        robot.setSerialNumber(UUID.randomUUID().toString());
        robot.setRobotName("PermBot");
        robot.setStatus("IDLE");
        robot = robots.saveAndFlush(robot);
        robotId = robot.getRobotId();

        var w = new Workflow();
        w.setHouse(house);
        w.setMap(m);
        w.setWorkflowKey(UUID.randomUUID());
        w.setVersionNo(1);
        w.setWorkflowName("Patrol Hall");
        w.setWorkflowType("PATROL");
        w.setStatus(WorkflowStatus.ACTIVE);
        w.setTemplate(false);
        w.setVariableContract(Map.of());
        activeWorkflowId = workflows.saveAndFlush(w).getWorkflowId();

        var t = new WorkflowTask();
        t.setWorkflow(w);
        t.setTaskName("Wait");
        t.setSequenceNo(1);
        t.setStatus(DefinitionStatus.ENABLED);
        t.setRequired(true);
        workflowTasks.saveAndFlush(t);

        var st = new TaskStep();
        st.setWorkflowTask(t);
        st.setSequenceNo(1);
        st.setStepName("Wait 1s");
        st.setStepType("CONDITION");
        st.setAction("WAIT");
        st.setStatus(DefinitionStatus.ENABLED);
        st.setStaticConfig(Map.of("schemaVersion", 1, "duration_seconds", 1));
        st.setInputContract(Map.of());
        st.setOutputMapping(Map.of());
        workflowSteps.saveAndFlush(st);
    }

    private Long account(String name) {
        var a = new Account();
        a.setEmail(UUID.randomUUID() + "@example.com");
        a.setFullName(name);
        a.setStatus(AccountStatus.ACTIVE);
        a.setEmailVerifiedAt(Instant.now());
        a.setPasswordHash("fixture");
        a.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        a.setUpdatedAt(a.getCreatedAt());
        return accounts.saveAndFlush(a).getAccountId();
    }

    private Long addMember(Long hid, Long accId, String displayName) {
        var m = new HouseMember();
        m.setHouse(houseRepo.findById(hid).orElseThrow());
        m.setAccount(accounts.findById(accId).orElseThrow());
        m.setDisplayName(displayName);
        m.setRole(MemberRole.MEMBER);
        m.setStatus(MemberStatus.ACTIVE);
        return members.saveAndFlush(m).getHouseMemberId();
    }

    private static String codeOf(Throwable t) {
        assertThat(t).isInstanceOf(ApiException.class);
        return ((ApiException) t).code();
    }

    @Test
    void apiEnforcesOwnerOnlyManagementSelfViewAndOptimisticLocking() throws Exception {
        String ownerToken = "Bearer " + jwt.issue(ownerId);
        String memberAToken = "Bearer " + jwt.issue(memberAId);

        mvc.perform(get("/api/houses/{houseId}/member-permissions", houseId).header("Authorization", ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].role").value("OWNER"))
                .andExpect(jsonPath("$.data[0].liveViewEnabled").value(true))
                .andExpect(jsonPath("$.data[0].workflowManageEnabled").value(true));

        mvc.perform(get("/api/houses/{houseId}/member-permissions", houseId).header("Authorization", memberAToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));

        mvc.perform(put("/api/houses/{houseId}/member-permissions/{memberId}", houseId, memberAMembershipId)
                        .header("Authorization", memberAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"liveViewEnabled\":true,\"historyEnabled\":false,\"mediaEnabled\":false," +
                                "\"teleopEnabled\":false,\"missionRunEnabled\":false,\"robotCommandEnabled\":false," +
                                "\"workflowManageEnabled\":false,\"revision\":0}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));

        mvc.perform(put("/api/houses/{houseId}/member-permissions/{memberId}", houseId, ownerMembershipId)
                        .header("Authorization", ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"liveViewEnabled\":true,\"historyEnabled\":true,\"mediaEnabled\":true," +
                                "\"teleopEnabled\":true,\"missionRunEnabled\":true,\"robotCommandEnabled\":true," +
                                "\"workflowManageEnabled\":true,\"revision\":0}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CANNOT_MODIFY_OWNER_PERMISSIONS"));

        // First update succeeds and increments revision 0 -> 1
        var updatedJson = mvc.perform(put("/api/houses/{houseId}/member-permissions/{memberId}", houseId, memberAMembershipId)
                        .header("Authorization", ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"liveViewEnabled\":true,\"historyEnabled\":true,\"mediaEnabled\":false," +
                                "\"teleopEnabled\":true,\"missionRunEnabled\":false,\"robotCommandEnabled\":true," +
                                "\"workflowManageEnabled\":false,\"revision\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.customized").value(true))
                .andExpect(jsonPath("$.data.revision").value(1))
                .andExpect(jsonPath("$.data.teleopEnabled").value(true))
                .andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(updatedJson).path("data").path("revision").asLong()).isEqualTo(1L);

        // Stale revision 0 fails with 409 POLICY_REVISION_CONFLICT
        mvc.perform(put("/api/houses/{houseId}/member-permissions/{memberId}", houseId, memberAMembershipId)
                        .header("Authorization", ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"liveViewEnabled\":false,\"historyEnabled\":false,\"mediaEnabled\":false," +
                                "\"teleopEnabled\":false,\"missionRunEnabled\":false,\"robotCommandEnabled\":false," +
                                "\"workflowManageEnabled\":false,\"revision\":0}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POLICY_REVISION_CONFLICT"));

        // The committed update is announced once. Rejected changes emit nothing.
        var event = org.mockito.ArgumentCaptor.forClass(com.hsmibot.realtime.RealtimeEvent.class);
        org.mockito.Mockito.verify(broker).convertAndSend(
                org.mockito.ArgumentMatchers.eq("/topic/houses/" + houseId + "/members"), event.capture());
        assertThat(event.getValue().eventType()).isEqualTo("permissions.changed");
        assertThat(event.getValue().houseId()).isEqualTo(houseId);
        assertThat(event.getValue().data()).isEmpty();

        // Member inspects own effective permissions
        mvc.perform(get("/api/houses/{houseId}/member-permissions/me", houseId).header("Authorization", memberAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.houseMemberId").value(memberAMembershipId))
                .andExpect(jsonPath("$.data.historyEnabled").value(true))
                .andExpect(jsonPath("$.data.teleopEnabled").value(true))
                .andExpect(jsonPath("$.data.robotCommandEnabled").value(true))
                .andExpect(jsonPath("$.data.missionRunEnabled").value(false))
                .andExpect(jsonPath("$.data.workflowManageEnabled").value(false));
    }

    @Test
    void disjointMemberPermissionsAreEnforcedAcrossAlertsTeleopMissionsVoiceAndWorkflows() {
        // memberA: HISTORY, TELEOP, ROBOT_COMMAND
        var revA = policies.updateMemberPermissions(ownerId, houseId, memberAMembershipId,
                new HousePolicyService.MemberPermissionUpdate(false, true, false, true, false, true, false, 0L)).revision();
        // memberB: MISSION_RUN, WORKFLOW_MANAGE
        policies.updateMemberPermissions(ownerId, houseId, memberBMembershipId,
                new HousePolicyService.MemberPermissionUpdate(false, false, false, false, true, false, true, 0L));

        // 1. HISTORY -> Alert recipient distribution & history query
        alerts.distributeEnvironmentAlert(robot, "GAS_LEAK", "CRITICAL", "Gas Alert", "Gas detected",
                "dedupe-" + UUID.randomUUID(), "cool-" + UUID.randomUUID(), LocalDateTime.now().plusMinutes(5));
        assertThat(alertRecipients.findHistory(memberAId, houseId, null, null, null, Pageable.unpaged()).getTotalElements()).isEqualTo(1L);
        assertThat(alertRecipients.findHistory(memberBId, houseId, null, null, null, Pageable.unpaged()).getTotalElements()).isEqualTo(0L);

        // 2. TELEOP -> Teleop preflight + dispatch admission + instant cache revocation
        assertThat(missions.activeTeleopMission(memberAId, houseId, robotId)).isEmpty();
        assertThatThrownBy(() -> teleop.dispatchTeleop(memberAId, houseId, new TeleopRequest(0.1, 0.0, robotId, "sess-a", 1L)))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo("TELEOP_UNAVAILABLE"));
        assertThatThrownBy(() -> missions.activeTeleopMission(memberBId, houseId, robotId))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo("HOUSE_POLICY_DENIED"));
        assertThatThrownBy(() -> teleop.dispatchTeleop(memberBId, houseId, new TeleopRequest(0.1, 0.0, robotId, "sess-b", 1L)))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo("HOUSE_POLICY_DENIED"));

        policies.updateMemberPermissions(ownerId, houseId, memberAMembershipId,
                new HousePolicyService.MemberPermissionUpdate(false, true, false, false, false, true, false, revA));
        assertThatThrownBy(() -> teleop.dispatchTeleop(memberAId, houseId, new TeleopRequest(0.1, 0.0, robotId, "sess-a2", 2L)))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo("HOUSE_POLICY_DENIED"));

        // 3. MISSION_RUN -> Mission create & DirectGoal create
        var createdMission = missions.create(memberBId, houseId,
                new MissionDtos.Create(robotId, "MemberB Mission", "MANUAL", null, null, activeWorkflowId));
        assertThat(createdMission.id()).isPositive();
        assertThatThrownBy(() -> missions.create(memberAId, houseId,
                new MissionDtos.Create(robotId, "MemberA Mission", "MANUAL", null, null, activeWorkflowId)))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo("HOUSE_POLICY_DENIED"));
        assertThatThrownBy(() -> directGoals.create(memberAId, houseId, robotId, new DirectGoalRequest(mapId, 1.0, 1.0, 0.0, null, null), null))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo("HOUSE_POLICY_DENIED"));

        // 4. ROBOT_COMMAND -> Voice command & AI conversations
        var voiceRes = voice.analyze(memberAId, houseId, new VoiceCommandDtos.Request("xin chao robot", false, null));
        assertThat(voiceRes.status()).isEqualTo("REJECTED");
        var conv = conversations.create(memberAId, houseId, new AiConversationDtos.CreateRequest("Chat A"));
        assertThat(conversations.get(memberAId, houseId, conv.id()).title()).isEqualTo("Chat A");
        assertThatThrownBy(() -> conversations.get(memberBId, houseId, conv.id()))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo("HOUSE_POLICY_DENIED"));
        assertThatThrownBy(() -> voice.analyze(memberBId, houseId, new VoiceCommandDtos.Request("xin chao robot", false, null)))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo("HOUSE_POLICY_DENIED"));
        assertThatThrownBy(() -> conversations.create(memberBId, houseId, new AiConversationDtos.CreateRequest("Chat B")))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo("HOUSE_POLICY_DENIED"));

        // 5. WORKFLOW_MANAGE -> Workflow create/list(DRAFT) & Schedule create
        var draftWf = workflowService.create(memberBId, houseId, new WorkflowWrite("MemberB Workflow", null, false, Map.of()));
        assertThat(workflowService.list(memberBId, houseId, WorkflowStatus.DRAFT, 0, 20).items())
                .extracting(w -> w.workflowId()).contains(draftWf.workflowId());
        var sched = schedules.create(memberBId, houseId, new ScheduleDtos.Write(
                "Morning B", "Test", activeWorkflowId, "FIXED", robotId, "CRON", "0 0 8 * * *",
                null, "Asia/Ho_Chi_Minh", null, null, false, "SKIP", 0));
        assertThat(sched.scheduleId()).isPositive();

        assertThatThrownBy(() -> workflowService.create(memberAId, houseId, new WorkflowWrite("MemberA Workflow", null, false, Map.of())))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo("HOUSE_POLICY_DENIED"));
        assertThatThrownBy(() -> workflowService.list(memberAId, houseId, WorkflowStatus.DRAFT, 0, 20))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo("WORKFLOW_ACCESS_DENIED"));
        assertThatThrownBy(() -> schedules.create(memberAId, houseId, new ScheduleDtos.Write(
                "Morning A", "Test", activeWorkflowId, "FIXED", robotId, "CRON", "0 0 8 * * *",
                null, "Asia/Ho_Chi_Minh", null, null, false, "SKIP", 0)))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo("HOUSE_POLICY_DENIED"));
    }
}
