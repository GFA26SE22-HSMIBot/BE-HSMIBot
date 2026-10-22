package com.hsmibot.security;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.service.*;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.dto.HouseDtos.HouseWrite;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.house.service.*;
import com.hsmibot.mapping.entity.*;
import com.hsmibot.mapping.repository.*;
import com.hsmibot.workflow.dto.WorkflowDtos.*;
import com.hsmibot.workflow.entity.DefinitionStatus;
import com.hsmibot.workflow.library.*;
import com.hsmibot.workflow.library.LibraryDtos.*;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.entity.*;
import com.hsmibot.mission.repository.*;
import com.hsmibot.mission.service.MissionService;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest @AutoConfigureMockMvc @ActiveProfiles("test")
class RoleAuthorizationIntegrationTest {
    @org.springframework.test.context.bean.override.mockito.MockitoBean com.hsmibot.mission.execution.RobotExecutionPort executionPort;
    @Autowired org.springframework.context.ConfigurableApplicationContext context;
    @org.springframework.test.context.bean.override.mockito.MockitoBean GoogleTokenVerifier google;
    @Autowired com.hsmibot.auth.repository.AccountIdentityRepository identities;
    @Autowired AccountRepository accounts;
    @Autowired PasswordEncoder passwords;
    @Autowired HouseService houses;
    @Autowired HouseRepository houseRepo;
    @Autowired HouseMemberRepository members;
    @Autowired OwnershipService ownership;
    @Autowired OwnershipRequestRepository requests;
    @Autowired ReauthenticationService reauth;
    @Autowired ReauthenticationRepository proofs;
    @Autowired HousePolicyService policies;
    @Autowired AdminService adminService;
    @Autowired SecurityAuditRepository audits;
    @Autowired WorkflowLibraryService library;
    @Autowired LibraryVersionRepository versions;
    @Autowired MapRepository maps;
    @Autowired EndpointRepository endpoints;
    @Autowired RobotRepository robots;
    @Autowired com.hsmibot.alert.service.AlertDistributionService distribution;
    @Autowired com.hsmibot.alert.service.AlertService alertService;
    @Autowired com.hsmibot.media.service.MediaService mediaService;
    @Autowired MissionService missions;
    @Autowired MissionRepository missionRepo;
    @Autowired JwtService jwt;
    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @Autowired PlatformTransactionManager manager;
    Long owner,member,other,admin,admin2,hid,mid,robotId;
    static final String PASSWORD="Test-password-2026";
    @BeforeEach void setup(){
        org.mockito.Mockito.when(executionPort.available(org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        owner=account(SystemRole.USER);member=account(SystemRole.USER);other=account(SystemRole.USER);
        admin=account(SystemRole.ADMIN);admin2=account(SystemRole.ADMIN);
        hid=houses.create(owner,new HouseWrite("Role test",null,null)).house().houseId();
        var m=new HouseMember();m.setHouse(houseRepo.findById(hid).orElseThrow());m.setAccount(accounts.findById(member).orElseThrow());
        m.setRole(MemberRole.MEMBER);m.setStatus(MemberStatus.ACTIVE);m.setDisplayName("Member");m.setJoinedAt(now());m.setCreatedAt(now());m.setUpdatedAt(now());mid=members.saveAndFlush(m).getHouseMemberId();
        var robot=new Robot();robot.setHouse(houseRepo.findById(hid).orElseThrow());robot.setRobotName("Test");robot.setSerialNumber(UUID.randomUUID().toString());robotId=robots.saveAndFlush(robot).getRobotId();
    }
    Long account(SystemRole role){
        var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName("Role tester");a.setSystemRole(role);a.setStatus(AccountStatus.ACTIVE);
        a.setEmailVerifiedAt(Instant.now());a.setPasswordHash(passwords.encode(PASSWORD));a.setCreatedAt(now());a.setUpdatedAt(now());return accounts.saveAndFlush(a).getAccountId();
    }
    LocalDateTime now(){return LocalDateTime.now(ZoneOffset.UTC);}
    String proof(Long id){return reauth.issue(id,new ReauthenticationService.Request(PASSWORD,null)).proof();}
    void denied(Runnable r,String code){assertThatThrownBy(r::run).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo(code));}
    @Test void systemAndHouseRolesAreIndependentAndAdminCannotJoin(){
        denied(()->houses.create(admin,new HouseWrite("Forbidden",null,null)),"ADMIN_HOUSE_ACCESS_DENIED");
        denied(()->houses.get(admin,hid),"ADMIN_HOUSE_ACCESS_DENIED");
        denied(()->library.create(owner,new DefinitionWrite("private","Not allowed")),"SYSTEM_ADMIN_REQUIRED");
        assertThat(accounts.findById(owner).orElseThrow().getSystemRole()).isEqualTo(SystemRole.USER);
        assertThat(houses.get(owner,hid).membership().role()).isEqualTo(MemberRole.OWNER);
    }
    @Test void adminFilterDeniesAllPrivateNamespacesAndUserCannotSpoofAdmin() throws Exception {
        for(String path:List.of("/api/houses","/api/houses/"+hid,"/api/missions/1","/api/media/alert/1","/api/alerts","/api/notifications","/api/maps/1","/api/workflow-library"))
            mvc.perform(get(path).header("Authorization","Bearer "+jwt.issue(admin))).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ADMIN_HOUSE_ACCESS_DENIED"));
        mvc.perform(get("/api/admin/accounts").header("Authorization","Bearer "+jwt.issue(owner)).header("X-Account-Id",admin))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("SYSTEM_ADMIN_REQUIRED"));
        mvc.perform(get("/api/admin/accounts").header("Authorization","Bearer "+jwt.issue(admin)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.content[0].passwordHash").doesNotExist());
        mvc.perform(get("/api/accounts/me").header("Authorization","Bearer "+jwt.issue(admin)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.systemRole").value("ADMIN"));
    }
    @Test void stepTypeCatalogRequiresAuthenticationAndIsReachableWithBearer() throws Exception {
        mvc.perform(get("/api/step-types"))
            .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/step-types").header("Authorization", "Bearer "+jwt.issue(owner)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].stepType").value("NAVIGATE"));
        mvc.perform(get("/api/step-types/NAVIGATE").header("Authorization", "Bearer "+jwt.issue(owner)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.stepType").value("NAVIGATE"));
    }
    @Test void staleTokenCannotKeepSystemAdminPrivileges() throws Exception {
        String token=jwt.issue(admin);var a=accounts.findById(admin).orElseThrow();a.setSystemRole(SystemRole.USER);accounts.saveAndFlush(a);
        mvc.perform(get("/api/admin/accounts").header("Authorization","Bearer "+token)).andExpect(status().isForbidden());
    }
    @Test void transferRequiresRecipientConfirmationAndUpdatesBothOwnershipReferences(){
        var r=ownership.create(owner,hid,new OwnershipService.Create(mid,proof(owner)));
        assertThat(houses.get(owner,hid).membership().role()).isEqualTo(MemberRole.OWNER);
        denied(()->ownership.accept(other,hid,r.requestId(),new OwnershipService.Confirm(proof(other)),"TRANSFER"),"HOUSE_ACCESS_DENIED");
        var result=ownership.accept(member,hid,r.requestId(),new OwnershipService.Confirm(proof(member)),"TRANSFER");
        assertThat(result.status()).isEqualTo("ACCEPTED");assertThat(houseRepo.findById(hid).orElseThrow().getOwnerAccount().getAccountId()).isEqualTo(member);
        assertThat(houses.get(owner,hid).membership().role()).isEqualTo(MemberRole.MEMBER);
        assertThat(houses.get(member,hid).membership().role()).isEqualTo(MemberRole.OWNER);
        assertThat(ownership.accept(member,hid,r.requestId(),new OwnershipService.Confirm("already-used"),"TRANSFER").status()).isEqualTo("ACCEPTED");
        denied(()->houses.leave(member,hid),"HOUSE_OWNER_PROTECTED");
        denied(()->houses.update(owner,hid,new HouseWrite("Forbidden",null,null)),"HOUSE_OWNER_REQUIRED");
    }
    @Test void transferRejectsWrongHouseExpiredRequestsAndRemovedRecipient(){
        var r=ownership.create(owner,hid,new OwnershipService.Create(mid,proof(owner)));
        var otherHouse=houses.create(other,new HouseWrite("Other",null,null)).house().houseId();
        denied(()->ownership.accept(member,otherHouse,r.requestId(),new OwnershipService.Confirm("unused"),"TRANSFER"),"OWNERSHIP_REQUEST_NOT_FOUND");
        var entity=requests.findById(r.requestId()).orElseThrow();entity.setExpiresAt(Instant.now().minusSeconds(1));entity.setCreatedAt(Instant.now().minusSeconds(100));requests.saveAndFlush(entity);
        denied(()->ownership.accept(member,hid,r.requestId(),new OwnershipService.Confirm("unused"),"TRANSFER"),"OWNERSHIP_TRANSFER_EXPIRED");
        var next=ownership.create(owner,hid,new OwnershipService.Create(mid,proof(owner)));houses.remove(owner,hid,mid);
        denied(()->ownership.accept(member,hid,next.requestId(),new OwnershipService.Confirm("unused"),"TRANSFER"),"TARGET_NOT_ELIGIBLE");
    }
    @Test void proofCannotBeReusedOrUsedByAnotherAccount(){
        String p=proof(owner);ownership.create(owner,hid,new OwnershipService.Create(mid,p));
        denied(()->reauth.consume(owner,p),"REAUTHENTICATION_REQUIRED");
        String q=proof(member);
        denied(()->reauth.consume(owner,q),"REAUTHENTICATION_REQUIRED");
    }
    @Test void recoveryRequiresIndependentAdminAndRecipientEvenWhenOwnerIsInactive(){
        var a=accounts.findById(owner).orElseThrow();a.deactivate();accounts.saveAndFlush(a);
        var r=ownership.recover(admin,new OwnershipService.Recovery(hid,mid,"Verified recovery","TEST-001",proof(admin)));
        denied(()->ownership.approve(admin,r.requestId(),new OwnershipService.Confirm(proof(admin))),"INDEPENDENT_APPROVAL_REQUIRED");
        denied(()->ownership.accept(member,hid,r.requestId(),new OwnershipService.Confirm("unused"),"RECOVERY"),"RECOVERY_APPROVAL_REQUIRED");
        ownership.approve(admin2,r.requestId(),new OwnershipService.Confirm(proof(admin2)));
        ownership.accept(member,hid,r.requestId(),new OwnershipService.Confirm(proof(member)),"RECOVERY");
        assertThat(houses.get(member,hid).membership().role()).isEqualTo(MemberRole.OWNER);
        denied(()->houses.get(admin,hid),"ADMIN_HOUSE_ACCESS_DENIED");
    }
    @Test void policiesDefaultToDenyAndOnlyOwnerCanUpdate(){
        denied(()->policies.require(member,hid,HousePolicyService.Permission.MEDIA),"HOUSE_POLICY_DENIED");
        denied(()->policies.update(member,hid,new HousePolicyService.Policy(true,true,true,0)),"HOUSE_OWNER_REQUIRED");
        var p=policies.update(owner,hid,new HousePolicyService.Policy(false,true,true,0));
        policies.require(member,hid,HousePolicyService.Permission.MEDIA);
        policies.update(owner,hid,new HousePolicyService.Policy(false,false,false,p.revision()));
        denied(()->policies.require(member,hid,HousePolicyService.Permission.MEDIA),"HOUSE_POLICY_DENIED");
    }
    @Test void deactivatePreservesMembershipAndOldJwtIsRejected() throws Exception {
        String token=jwt.issue(owner);adminService.status(admin,owner,new AdminService.Change("Test suspension",proof(admin)),false);
        assertThat(members.findByHouseHouseIdAndAccountAccountId(hid,owner).orElseThrow().getRole()).isEqualTo(MemberRole.OWNER);
        mvc.perform(get("/api/houses/{id}",hid).header("Authorization","Bearer "+token)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
        adminService.status(admin,owner,new AdminService.Change("Test restore",proof(admin)),true);
        assertThat(accounts.findById(owner).orElseThrow().getStatus()).isEqualTo(AccountStatus.ACTIVE);
    }
    @Test void reauthenticationRejectsBadPasswordAndRetainsRateLimit(){
        for(int i=0;i<5;i++)denied(()->reauth.issue(other,new ReauthenticationService.Request("wrong",null)),"REAUTHENTICATION_FAILED");
        denied(()->reauth.issue(other,new ReauthenticationService.Request(PASSWORD,null)),"REAUTHENTICATION_RATE_LIMITED");
    }
    @Test void auditAndSystemSettingsHaveNoHouseBypass(){
        var updated=adminService.setting(admin,"maintenance.message",new AdminService.Setting("Scheduled maintenance",0));assertThat(updated.value()).isEqualTo("Scheduled maintenance");
        denied(()->adminService.setting(admin,"jwt.secret",new AdminService.Setting("invalid",0)),"SETTING_KEY_NOT_ALLOWED");
        denied(()->adminService.audit(owner,0,10),"SYSTEM_ADMIN_REQUIRED");assertThat(adminService.audit(admin,0,100).getContent()).anyMatch(e->e.getAction().equals("SYSTEM_SETTING_UPDATED"));
    }
    @Test void googleReauthenticationRequiresTheLinkedSubject(){
        var identity=new com.hsmibot.auth.entity.AccountIdentity();identity.setAccount(accounts.findById(member).orElseThrow());identity.setProvider("GOOGLE");identity.setProviderSubject("linked-subject-"+member);identity.setProviderEmail(accounts.findById(member).orElseThrow().getEmail());identity.setCreatedAt(Instant.now());identities.saveAndFlush(identity);
        org.mockito.Mockito.when(google.verify("linked-token")).thenReturn(new GoogleTokenVerifier.Identity("linked-subject-"+member,identity.getProviderEmail(),"Member",null));
        assertThat(reauth.issue(member,new ReauthenticationService.Request(null,"linked-token")).proof()).isNotBlank();
        org.mockito.Mockito.when(google.verify("other-token")).thenReturn(new GoogleTokenVerifier.Identity("another-subject",identity.getProviderEmail(),"Member",null));
        denied(()->reauth.issue(member,new ReauthenticationService.Request(null,"other-token")),"REAUTHENTICATION_FAILED");
    }
    @Test void adminToolBootstrapsIdempotentlyAndCannotPromoteHouseMembers(){
        String email="bootstrap-"+UUID.randomUUID()+"@example.com";
        tool(Map.of("HSMIBOT_ADMIN_ACTION","bootstrap","HSMIBOT_ADMIN_EMAIL",email,"HSMIBOT_ADMIN_REASON","Test operator verified email","HSMIBOT_ADMIN_EMAIL_VERIFIED","true","HSMIBOT_ADMIN_PASSWORD",PASSWORD));
        var first=accounts.findByEmail(email).orElseThrow();String originalHash=first.getPasswordHash();
        tool(Map.of("HSMIBOT_ADMIN_ACTION","bootstrap","HSMIBOT_ADMIN_EMAIL",email,"HSMIBOT_ADMIN_REASON","Idempotent test"));
        assertThat(accounts.findByEmail(email).orElseThrow().getPasswordHash()).isEqualTo(originalHash);
        assertThat(first.getSystemRole()).isEqualTo(SystemRole.ADMIN);
        assertThatThrownBy(()->tool(Map.of("HSMIBOT_ADMIN_ACTION","bootstrap","HSMIBOT_ADMIN_EMAIL",accounts.findById(owner).orElseThrow().getEmail(),"HSMIBOT_ADMIN_REASON","Forbidden promotion"))).hasMessageContaining("Existing USER");
        assertThatThrownBy(()->tool(Map.of("HSMIBOT_ADMIN_ACTION","grant","HSMIBOT_ADMIN_EMAIL",accounts.findById(member).orElseThrow().getEmail(),"HSMIBOT_ADMIN_REASON","Forbidden promotion","HSMIBOT_ADMIN_ACTOR_ID",admin.toString()))).hasMessageContaining("membership/ownership");
        var properties=Map.of("HSMIBOT_ADMIN_ACTION","grant","HSMIBOT_ADMIN_EMAIL",accounts.findById(other).orElseThrow().getEmail(),"HSMIBOT_ADMIN_REASON","Approved operator grant","HSMIBOT_ADMIN_ACTOR_ID",admin.toString());tool(properties);
        assertThat(accounts.findById(other).orElseThrow().getSystemRole()).isEqualTo(SystemRole.ADMIN);
        var revoke=new HashMap<String,String>(properties);revoke.put("HSMIBOT_ADMIN_ACTION","revoke");tool(revoke);
        assertThat(accounts.findById(other).orElseThrow().getSystemRole()).isEqualTo(SystemRole.USER);
    }
    void tool(Map<String,String> properties){
        var env=context.getEnvironment();env.getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource("adminToolTest",new HashMap<String,Object>(properties)));
        try{AdminTool.run(context);}finally{env.getPropertySources().remove("adminToolTest");}
    }
    @Test void lastActiveAdminCannotBeDisabled(){
        new TransactionTemplate(manager).executeWithoutResult(tx->{
            for(var a:accounts.lockAdmins())if(!a.getAccountId().equals(admin)){a.deactivate();accounts.save(a);}accounts.flush();
            // The nested service marks this transaction rollback-only on its expected rejection.
            denied(()->adminService.status(admin,admin,new AdminService.Change("Forbidden last admin", "unused"),false),"LAST_ACTIVE_ADMIN");tx.setRollbackOnly();
        });
    }
    @Test void alertsAndMediaUseCurrentPolicyAndNewOwnerCanReadOldAlerts(){
        var m=missions.create(owner,hid,new MissionDtos.Create(robotId,"Alert source","PATROL",0,null,null,null));
        var event=missions.appendEvent(owner,m.id(),new MissionDtos.Event(UUID.randomUUID().toString(),"SMOKE","HIGH",null,"Smoke",null,null,null,null,now(),null));
        var alert=distribution.distribute(owner,event.id());assertThat(alert.recipientCount()).isEqualTo(1);
        var media=mediaService.create(owner,new com.hsmibot.media.api.MediaRequest("IMAGE","test.jpg","image/jpeg",1L,"private/test.jpg",null,null,alert.alertId(),null));
        denied(()->mediaService.byAlert(member,alert.alertId()),"HOUSE_POLICY_DENIED");
        policies.update(owner,hid,new HousePolicyService.Policy(false,true,true,0));
        assertThat(alertService.get(member,alert.alertId()).id()).isEqualTo(alert.alertId());
        assertThat(mediaService.byAlert(member,alert.alertId())).hasSize(1);
        denied(()->mediaService.delete(member,media.id()),"HOUSE_OWNER_REQUIRED");
        var r=ownership.create(owner,hid,new OwnershipService.Create(mid,proof(owner)));
        ownership.accept(member,hid,r.requestId(),new OwnershipService.Confirm(proof(member)),"TRANSFER");
        var p=policies.get(member,hid);policies.update(member,hid,new HousePolicyService.Policy(false,false,false,p.revision()));
        assertThat(alertService.get(member,alert.alertId()).id()).isEqualTo(alert.alertId());
        alertService.markRead(member,alert.alertId(),true);
        assertThat(mediaService.byAlert(member,alert.alertId())).hasSize(1);
        denied(()->mediaService.byAlert(owner,alert.alertId()),"HOUSE_POLICY_DENIED");
        assertThatThrownBy(()->alertService.get(owner,alert.alertId())).isInstanceOf(com.hsmibot.alert.service.AlertService.ResourceNotFoundException.class);
        denied(()->mediaService.byAlert(admin,alert.alertId()),"ADMIN_HOUSE_ACCESS_DENIED");
    }
    @Test void libraryRejectsNullPatrolPatternBeforePublishing(){
        var d=library.create(admin,new DefinitionWrite("invalid-"+UUID.randomUUID(),"Invalid patrol"));
        var config=new HashMap<String,Object>();config.put("schemaVersion",1);config.put("zoneKey",Map.of("$parameter","zone"));config.put("pathPattern",null);
        var bp=new Blueprint(new WorkflowWrite("Patrol",null,"PATROL",true,Map.of()),List.of(new Task(new TaskWrite("Patrol","NAVIGATE",null,true,DefinitionStatus.ENABLED),List.of(new StepWrite("Patrol","NAVIGATE","PATROL_ZONE",null,30,0,0,DefinitionStatus.ENABLED,config,Map.of(),Map.of())))),Map.of("zone",ParameterType.ZONE_KEY));
        denied(()->library.version(admin,d.getDefinitionId(),bp),"INVALID_BLUEPRINT");
    }
    Blueprint blueprint(){
        return new Blueprint(new WorkflowWrite("Shared patrol",null,"PATROL",true,Map.of()),
            List.of(new Task(new TaskWrite("Move","NAVIGATE",null,true,DefinitionStatus.ENABLED),List.of(
                new StepWrite("Start","NAVIGATE","MOVE_TO_POINT",null,30,0,0,DefinitionStatus.ENABLED,
                    Map.of("schemaVersion",1,"endpointKey",Map.of("$parameter","start"),"maxSpeed",0.15),Map.of(),Map.of())))),Map.of("start",ParameterType.ENDPOINT_KEY));
    }
    LibraryVersion published(){var d=library.create(admin,new DefinitionWrite("test-"+UUID.randomUUID(),"Shared"));var v=library.version(admin,d.getDefinitionId(),blueprint());return library.publish(admin,d.getDefinitionId(),v.getVersionId());}
    void mapping(){
        var map=new RobotMap();map.setHouse(houseRepo.findById(hid).orElseThrow());map.setMapName("Test");map.setStatus("READY");map.setRobotMapKey("map_"+hid);map.setFrameId("map");map.setOriginYaw(BigDecimal.ZERO);map.setBundleKey(UUID.randomUUID().toString());map.setResolution(BigDecimal.ONE);map.setOriginX(BigDecimal.ZERO);map.setOriginY(BigDecimal.ZERO);map.setWidth(10);map.setHeight(10);map.setCreatedAt(now());map=maps.saveAndFlush(map);
        var e=new Endpoint();e.setMap(map);e.setEndpointKey("EP_START");e.setEndpointName("Start");e.setFrameId("map");e.setStatus("ACTIVE");e.setPositionX(BigDecimal.ONE);e.setPositionY(BigDecimal.ONE);e.setOrientation(BigDecimal.ZERO);e.setCreatedAt(now());endpoints.saveAndFlush(e);
    }
    @Test void sharedVersionBindingAndMemberMissionPreserveLogicalWorkflowRelations(){
        mapping();var v=published();var b=library.bind(owner,hid,null,new BindingWrite(v.getVersionId(),Map.of("start","EP_START"),true,true,0));
        assertThat(b.getWorkflowId()).isNotNull();
        var m=missions.create(member,hid,new MissionDtos.Create(robotId,"Member run","PATROL",0,null,null,null,b.getBindingId()));
        var saved=missionRepo.findById(m.id()).orElseThrow();assertThat(saved.getWorkflow().getWorkflowId()).isEqualTo(b.getWorkflowId());
        assertThat(saved.getExecutionSnapshot()).containsKeys("workflow","parameters","versionId","bindingId");
        missions.transition(member,m.id(),MissionStatus.RUNNING,null);
        denied(()->missions.transition(other,m.id(),MissionStatus.PAUSED,null),"HOUSE_ACCESS_DENIED");
        library.withdraw(admin,v.getDefinitionId(),v.getVersionId());
        denied(()->missions.create(member,hid,new MissionDtos.Create(robotId,"Denied","PATROL",0,null,null,null,b.getBindingId())),"VERSION_NOT_PUBLISHED");
        missions.transition(member,m.id(),MissionStatus.CANCELLED,"Stop own run");
        assertThat(missionRepo.findById(m.id()).orElseThrow().getExecutionSnapshot()).isEqualTo(saved.getExecutionSnapshot());
        denied(()->library.update(admin,v.getDefinitionId(),v.getVersionId(),blueprint()),"VERSION_IMMUTABLE");
    }
    @Test void bindingRejectsCrossHouseResourceAndDisabledMemberExecution(){
        mapping();var v=published();
        denied(()->library.bind(owner,hid,null,new BindingWrite(v.getVersionId(),Map.of("start","OTHER_HOUSE_EP"),true,true,0)),"WORKFLOW_VALIDATION_FAILED");
        var b=library.bind(owner,hid,null,new BindingWrite(v.getVersionId(),Map.of("start","EP_START"),true,false,0));
        denied(()->missions.create(member,hid,new MissionDtos.Create(robotId,"Denied","PATROL",0,null,null,null,b.getBindingId())),"BINDING_EXECUTION_DENIED");
        assertThat(library.bindings(member,hid,0,20).getContent()).isEmpty();
    }
    @Test void memberCannotControlOwnersMissionOrAppendRobotEvents(){
        var m=missions.create(owner,hid,new MissionDtos.Create(robotId,"Owner run","PATROL",0,null,null,null));
        denied(()->missions.transition(member,m.id(),MissionStatus.RUNNING,null),"MISSION_CONTROL_DENIED");
        denied(()->missions.appendEvent(member,m.id(),new MissionDtos.Event(UUID.randomUUID().toString(),"TEST",null,null,null,null,null,null,null,now(),null)),"HOUSE_OWNER_REQUIRED");
    }
}
