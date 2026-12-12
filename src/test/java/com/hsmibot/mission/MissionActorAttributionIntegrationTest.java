package com.hsmibot.mission;

import com.hsmibot.account.entity.Account;
import com.hsmibot.account.entity.AccountStatus;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.service.JwtService;
import com.hsmibot.house.dto.HouseDtos.HouseWrite;
import com.hsmibot.house.entity.HouseMember;
import com.hsmibot.house.entity.MemberRole;
import com.hsmibot.house.entity.MemberStatus;
import com.hsmibot.house.repository.HouseMemberRepository;
import com.hsmibot.house.repository.HouseRepository;
import com.hsmibot.house.service.HousePolicyService;
import com.hsmibot.house.service.HouseService;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.repository.MapRepository;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.service.MissionService;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.workflow.entity.DefinitionStatus;
import com.hsmibot.workflow.entity.TaskStep;
import com.hsmibot.workflow.entity.Workflow;
import com.hsmibot.workflow.entity.WorkflowStatus;
import com.hsmibot.workflow.entity.WorkflowTask;
import com.hsmibot.workflow.repository.TaskStepRepository;
import com.hsmibot.workflow.repository.WorkflowRepository;
import com.hsmibot.workflow.repository.WorkflowTaskRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"app.robot.mqtt.enabled=false", "app.schedule.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MissionActorAttributionIntegrationTest {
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
    @Autowired WorkflowRepository workflows;
    @Autowired WorkflowTaskRepository workflowTasks;
    @Autowired TaskStepRepository workflowSteps;
    @Autowired MissionService missionService;

    private Long ownerId;
    private Long memberId;
    private Long memberMembershipId;
    private Long houseId;
    private Long robotId;
    private Long robot2Id;
    private Long activeWorkflowId;

    @BeforeEach
    void setup() {
        ownerId = account("Owner Full");
        memberId = account("Account Full Name");

        houseId = houses.create(ownerId, new HouseWrite("Actor House", null, null)).house().houseId();
        var house = houseRepo.findById(houseId).orElseThrow();

        var member = new HouseMember();
        member.setHouse(house);
        member.setAccount(accounts.findById(memberId).orElseThrow());
        member.setDisplayName("Nguyễn Công Hậu (Nhà)");
        member.setRole(MemberRole.MEMBER);
        member.setStatus(MemberStatus.ACTIVE);
        member.setJoinedAt(LocalDateTime.now(ZoneOffset.UTC));
        memberMembershipId = members.saveAndFlush(member).getHouseMemberId();

        var m = new RobotMap();
        m.setHouse(house);
        m.setMapName("Main Map");
        m.setStatus("READY");
        m.setRobotMapKey("map_actor_" + UUID.randomUUID().toString().substring(0, 8));
        m.setFrameId("map");
        m.setResolution(new BigDecimal("0.5"));
        m.setOriginX(new BigDecimal("-2"));
        m.setOriginY(new BigDecimal("-2"));
        m.setWidth(20);
        m.setHeight(20);
        m.setOriginYaw(BigDecimal.ZERO);
        m.setBundleKey(UUID.randomUUID().toString());
        Long mapId = maps.saveAndFlush(m).getMapId();

        house.setActiveMapId(mapId);
        houseRepo.saveAndFlush(house);

        var robot = new Robot();
        robot.setHouse(house);
        robot.setSerialNumber(UUID.randomUUID().toString());
        robot.setRobotName("ActorBot");
        robot.setStatus("IDLE");
        robotId = robots.saveAndFlush(robot).getRobotId();

        var robot2 = new Robot();
        robot2.setHouse(house);
        robot2.setSerialNumber(UUID.randomUUID().toString());
        robot2.setRobotName("ActorBot-2");
        robot2.setStatus("IDLE");
        robot2Id = robots.saveAndFlush(robot2).getRobotId();

        var w = new Workflow();
        w.setHouse(house);
        w.setMap(m);
        w.setWorkflowKey(UUID.randomUUID());
        w.setVersionNo(1);
        w.setWorkflowName("Patrol");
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

    private Long account(String fullName) {
        var a = new Account();
        a.setEmail(UUID.randomUUID() + "@example.com");
        a.setFullName(fullName);
        a.setStatus(AccountStatus.ACTIVE);
        a.setEmailVerifiedAt(Instant.now());
        a.setPasswordHash("fixture");
        a.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        a.setUpdatedAt(a.getCreatedAt());
        return accounts.saveAndFlush(a).getAccountId();
    }

    @Test
    void manualAndScheduledMissionsResolveCustomerFriendlyActorName() throws Exception {
        String ownerToken = "Bearer " + jwt.issue(ownerId);
        String memberToken = "Bearer " + jwt.issue(memberId);

        mvc.perform(put("/api/houses/{houseId}/member-permissions/{memberId}", houseId, memberMembershipId)
                .header("Authorization", ownerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"liveViewEnabled\":true,\"historyEnabled\":true,\"mediaEnabled\":false," +
                        "\"teleopEnabled\":false,\"missionRunEnabled\":true,\"robotCommandEnabled\":false," +
                        "\"workflowManageEnabled\":false,\"revision\":0}"))
            .andExpect(status().isOk());

        String body = json.writeValueAsString(new MissionDtos.Create(
            robotId, "Tuần tra phòng khách", "MANUAL", null, null, activeWorkflowId
        ));

        String createdJson = mvc.perform(post("/api/houses/{houseId}/missions", houseId)
                .header("Authorization", memberToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.requestedByAccountId").value(memberId))
            .andExpect(jsonPath("$.data.requestedByName").value("Nguyễn Công Hậu (Nhà)"))
            .andReturn().getResponse().getContentAsString();

        long manualId = json.readTree(createdJson).path("data").path("id").asLong();

        mvc.perform(get("/api/missions/{id}", manualId)
                .header("Authorization", memberToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.requestedByAccountId").value(memberId))
            .andExpect(jsonPath("$.data.requestedByName").value("Nguyễn Công Hậu (Nhà)"));

        var scheduled = missionService.create(
            ownerId,
            houseId,
            new MissionDtos.Create(robot2Id, "Tuần tra định kỳ", "SCHEDULE", null, null, activeWorkflowId)
        );

        mvc.perform(get("/api/missions/{id}", scheduled.id())
                .header("Authorization", memberToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.requestedByAccountId").doesNotExist())
            .andExpect(jsonPath("$.data.requestedByName").doesNotExist());

        mvc.perform(get("/api/houses/{houseId}/missions", houseId)
                .header("Authorization", memberToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content[?(@.id == " + manualId + ")].requestedByName").value("Nguyễn Công Hậu (Nhà)"))
            .andExpect(jsonPath("$.content[?(@.id == " + scheduled.id() + ")].requestedByName").value(org.hamcrest.Matchers.contains((Object) null)));
    }
}
