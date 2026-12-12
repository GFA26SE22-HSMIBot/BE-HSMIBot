package com.hsmibot.mission;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.service.JwtService;
import com.hsmibot.house.dto.HouseDtos.HouseWrite;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.house.service.HousePolicyService;
import com.hsmibot.house.service.HouseService;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;
import java.time.*;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MissionIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @Autowired JwtService jwt;
    @Autowired AccountRepository accounts;
    @Autowired HouseService houses;
    @Autowired HousePolicyService policies;
    @Autowired HouseRepository houseRepository;
    @Autowired HouseMemberRepository members;
    @Autowired RobotRepository robots;
    @Autowired com.hsmibot.workflow.repository.WorkflowRepository workflows;
    @Autowired com.hsmibot.workflow.repository.WorkflowTaskRepository workflowTasks;
    @Autowired com.hsmibot.workflow.repository.TaskStepRepository workflowSteps;
    Long owner, member, outsider, houseId, otherHouseId, robotId, workflowId;

    @BeforeEach void setup() {
        owner = account(); member = account(); outsider = account();
        houseId = houses.create(owner, new HouseWrite("Mission test", null, null)).house().houseId();
        otherHouseId = houses.create(outsider, new HouseWrite("Other house", null, null)).house().houseId();
        var membership = new HouseMember();
        membership.setHouse(houseRepository.findById(houseId).orElseThrow());
        membership.setAccount(accounts.findById(member).orElseThrow());
        membership.setDisplayName("Member"); membership.setRole(MemberRole.MEMBER);
        membership.setStatus(MemberStatus.ACTIVE); members.saveAndFlush(membership);
        var robot = new Robot(); robot.setHouse(houseRepository.findById(houseId).orElseThrow());
        robot.setSerialNumber(UUID.randomUUID().toString()); robot.setRobotName("Test robot");
        robotId = robots.saveAndFlush(robot).getRobotId();
        var w=new com.hsmibot.workflow.entity.Workflow();w.setHouse(houseRepository.findById(houseId).orElseThrow());w.setWorkflowKey(UUID.randomUUID());w.setVersionNo(1);w.setWorkflowName("Wait");w.setWorkflowType("INSPECTION");w.setStatus(com.hsmibot.workflow.entity.WorkflowStatus.ACTIVE);w.setTemplate(false);w.setVariableContract(java.util.Map.of());workflowId=workflows.saveAndFlush(w).getWorkflowId();
        var t=new com.hsmibot.workflow.entity.WorkflowTask();t.setWorkflow(w);t.setTaskName("Wait");t.setSequenceNo(1);t.setStatus(com.hsmibot.workflow.entity.DefinitionStatus.ENABLED);t.setRequired(true);workflowTasks.saveAndFlush(t);
        var st=new com.hsmibot.workflow.entity.TaskStep();st.setWorkflowTask(t);st.setSequenceNo(1);st.setStepName("Wait");st.setStepType("CONDITION");st.setAction("WAIT");st.setStatus(com.hsmibot.workflow.entity.DefinitionStatus.ENABLED);st.setStaticConfig(java.util.Map.of("schemaVersion",1,"duration_seconds",1));st.setInputContract(java.util.Map.of());st.setOutputMapping(java.util.Map.of());workflowSteps.saveAndFlush(st);

    }
    Long account() {
        var a = new Account(); a.setEmail(UUID.randomUUID()+"@example.com"); a.setFullName("Mission tester");
        a.setStatus(AccountStatus.ACTIVE); a.setEmailVerifiedAt(Instant.now()); a.setPasswordHash("fixture");
        a.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC)); a.setUpdatedAt(a.getCreatedAt());
        return accounts.saveAndFlush(a).getAccountId();
    }
    Long create(Long accountId) throws Exception {
        var response = mvc.perform(post("/api/houses/{id}/missions", houseId)
            .header("Authorization", "Bearer " + jwt.issue(accountId)).contentType(MediaType.APPLICATION_JSON)
            .content("{\"robotId\":"+robotId+",\"name\":\"Inspect\",\"type\":\"INSPECTION\",\"workflowId\":"+workflowId+"}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.data.status").value("QUEUED")).andReturn();
        return json.readTree(response.getResponse().getContentAsString()).path("data").path("id").asLong();
    }
    String event(String key) {
        return "{\"idempotencyKey\":\""+key+"\",\"eventType\":\"WAYPOINT_REACHED\",\"occurredAt\":\"2026-10-18T10:00:00\"}";
    }
    @Test void jwtLifecycleAndHistoryWorkWithOpenSessionInViewDisabled() throws Exception {
        Long id = create(owner);
        mvc.perform(get("/api/missions/{id}",id).header("Authorization","Bearer "+jwt.issue(owner)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.houseId").value(houseId));
        mvc.perform(post("/api/missions/{id}/start",id).header("Authorization","Bearer "+jwt.issue(owner)))
            .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("ROBOT_EXECUTION_UNAVAILABLE"));
        for(String action:new String[]{"pause","resume"})mvc.perform(post("/api/missions/{id}/"+action,id).header("Authorization","Bearer "+jwt.issue(owner)))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MISSION_PAUSE_UNSUPPORTED"));
        mvc.perform(post("/api/missions/{id}/cancel",id).header("Authorization","Bearer "+jwt.issue(owner)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("CANCELLED"));
        mvc.perform(get("/api/missions/{id}/execution",id).header("Authorization","Bearer "+jwt.issue(owner)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("CANCELLED"))
            .andExpect(jsonPath("$.data.snapshot").isMap());
        mvc.perform(get("/api/missions/{id}/execution",id).param("includeSnapshot","false").header("Authorization","Bearer "+jwt.issue(owner)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("CANCELLED"))
            .andExpect(jsonPath("$.data.snapshot").doesNotExist());
    }

    @Test void anonymousAndHeaderOnlyRequestsCannotAccessAnyMissionRoute() throws Exception {
        for (String suffix : new String[]{"", "/execution"}) {
            mvc.perform(get("/api/missions/1"+suffix).header("X-Account-Id", owner)).andExpect(status().isUnauthorized());
        }
        for (String suffix : new String[]{"/start","/pause","/resume","/cancel","/events"}) {
            mvc.perform(post("/api/missions/1"+suffix).header("X-Account-Id", owner)
                .contentType(MediaType.APPLICATION_JSON).content(event("anonymous"))).andExpect(status().isUnauthorized());
        }
        mvc.perform(get("/api/houses/{id}/missions",houseId)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/houses/{id}/mission-events",houseId)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/houses/{id}/missions",houseId).contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isUnauthorized());
    }
    @Test void outsiderCannotReadMutateOrAppendAndCannotSpoofAccountHeader() throws Exception {
        Long id = create(owner);
        for (String suffix : new String[]{"", "/execution"}) {
            mvc.perform(get("/api/missions/"+id+suffix).header("Authorization","Bearer "+jwt.issue(outsider))
                .header("X-Account-Id",owner)).andExpect(status().isForbidden());
        }
        for (String suffix : new String[]{"/start","/pause","/resume","/cancel","/events"}) {
            mvc.perform(post("/api/missions/"+id+suffix).header("Authorization","Bearer "+jwt.issue(outsider))
                .contentType(MediaType.APPLICATION_JSON).content(event("outsider"))).andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/houses/{id}/mission-events",houseId).header("Authorization","Bearer "+jwt.issue(outsider)))
            .andExpect(status().isForbidden());
    }
    @Test void memberNeedsWorkflowAndRobotMustBelongToHouseAndRemovedMembershipLosesAccess() throws Exception {
        mvc.perform(post("/api/houses/{id}/missions",houseId).header("Authorization","Bearer "+jwt.issue(member))
            .contentType(MediaType.APPLICATION_JSON).content("{\"robotId\":"+robotId+",\"name\":\"Manual\",\"type\":\"PATROL\"}"))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("HOUSE_POLICY_DENIED"));
        Long memberMembershipId = members.findByHouseHouseIdAndAccountAccountId(houseId, member).orElseThrow().getHouseMemberId();
        policies.updateMemberPermissions(owner, houseId, memberMembershipId,
            new HousePolicyService.MemberPermissionUpdate(false, false, false, false, true, false, false, 0L));
        mvc.perform(post("/api/houses/{id}/missions",houseId).header("Authorization","Bearer "+jwt.issue(member))
            .contentType(MediaType.APPLICATION_JSON).content("{\"robotId\":"+robotId+",\"name\":\"Manual\",\"type\":\"PATROL\"}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("WORKFLOW_REQUIRED"));
        Long id = create(owner);
        mvc.perform(post("/api/houses/{id}/missions",otherHouseId).header("Authorization","Bearer "+jwt.issue(outsider))
            .contentType(MediaType.APPLICATION_JSON).content("{\"robotId\":"+robotId+",\"name\":\"Wrong house\",\"type\":\"PATROL\"}"))
            .andExpect(status().isNotFound());
        var m = members.findByHouseHouseIdAndAccountAccountId(houseId,member).orElseThrow();
        m.setStatus(MemberStatus.REMOVED); members.saveAndFlush(m);
        mvc.perform(get("/api/missions/{id}",id).header("Authorization","Bearer "+jwt.issue(member)))
            .andExpect(status().isForbidden());
    }
    @Test void listsSupportAbsentAndPresentFiltersAndRejectInvalidWindows() throws Exception {
        create(owner);
        mvc.perform(get("/api/houses/{id}/missions",houseId).header("Authorization","Bearer "+jwt.issue(owner)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(get("/api/houses/{id}/missions",houseId).param("status","QUEUED").param("robotId",robotId.toString())
            .param("from","2020-01-01T00:00:00").param("to","2100-01-01T00:00:00")
            .header("Authorization","Bearer "+jwt.issue(owner))).andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(get("/api/houses/{id}/missions",houseId).param("status","INVALID")
            .header("Authorization","Bearer "+jwt.issue(owner))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/houses/{id}/mission-events",houseId).param("from","2026-10-18T10:00:00").param("to","2026-10-18T09:00:00")
            .header("Authorization","Bearer "+jwt.issue(owner))).andExpect(status().isBadRequest());
    }
    @Test void eventReplayIsIdempotentAndCannotLeakEventsFromOtherMissions() throws Exception {
        Long id = create(owner); String key = UUID.randomUUID().toString(); Long eventId = null;
        for (int i=0;i<2;i++) {
            var response = mvc.perform(post("/api/missions/{id}/events",id).header("Authorization","Bearer "+jwt.issue(owner))
                .contentType(MediaType.APPLICATION_JSON).content(event(key))).andExpect(status().isCreated()).andReturn();
            long received = json.readTree(response.getResponse().getContentAsString()).path("data").path("id").asLong();
            if (eventId != null) assertThat(received).isEqualTo(eventId); eventId = received;
        }
        mvc.perform(get("/api/houses/{id}/mission-events",houseId).header("Authorization","Bearer "+jwt.issue(owner)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(get("/api/houses/{id}/mission-events",houseId).param("eventType","WAYPOINT_REACHED")
            .param("from","2026-10-18T00:00:00").param("to","2026-10-19T00:00:00")
            .header("Authorization","Bearer "+jwt.issue(owner))).andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(post("/api/missions/{id}/cancel",id).header("Authorization","Bearer "+jwt.issue(owner))).andExpect(status().isOk());
        Long other = create(owner);
        mvc.perform(post("/api/missions/{id}/events",other).header("Authorization","Bearer "+jwt.issue(owner))
            .contentType(MediaType.APPLICATION_JSON).content(event(key)))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MISSION_EVENT_KEY_CONFLICT"));
    }
    @Test void invalidEventAndOversizedCancelReasonDoNotMutateMission() throws Exception {
        Long id = create(owner);
        mvc.perform(post("/api/missions/{id}/events",id).header("Authorization","Bearer "+jwt.issue(owner))
            .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(post("/api/missions/{id}/cancel",id).param("reason","x".repeat(501))
            .header("Authorization","Bearer "+jwt.issue(owner))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/missions/{id}",id).header("Authorization","Bearer "+jwt.issue(owner)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("QUEUED"));
    }
    @Test void inactiveAccountCannotUsePreviouslyIssuedJwt() throws Exception {
        Long id = create(owner); String token = jwt.issue(member);
        var account = accounts.findById(member).orElseThrow(); account.deactivate(); accounts.saveAndFlush(account);
        mvc.perform(get("/api/missions/{id}",id).header("Authorization","Bearer "+token))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
    }
}
