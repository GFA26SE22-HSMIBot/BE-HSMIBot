package com.hsmibot.configsync;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.mapping.service.*;
import com.hsmibot.mapping.entity.EndpointType;
import com.hsmibot.mapping.entity.ZoneType;
import com.hsmibot.mapping.repository.MapRepository;
import com.hsmibot.mapping.dto.MappingDtos.*;
import com.hsmibot.configsync.service.*;
import com.hsmibot.configsync.api.ConfigurationSyncDtos.*;
import com.hsmibot.configsync.repository.ConfigurationSyncRepository;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.workflow.mqtt.MqttSettings;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.*;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import com.hsmibot.auth.service.JwtService;
import com.hsmibot.common.api.ApiException;
import tools.jackson.databind.json.JsonMapper;
import java.nio.file.*;
import java.time.Instant;
import java.math.BigDecimal;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"app.robot.mqtt.enabled=false","app.schedule.enabled=false","app.robot.gateway.shared-secret=offline-config-key"})
@AutoConfigureMockMvc @ActiveProfiles("test")
class ConfigurationSyncIntegrationTest {
 @Autowired ConfigurationSyncService sync; @Autowired ConfigurationSyncRepository requests;
 @Autowired MappingService mapping; @Autowired MapRepository maps; @Autowired RobotRepository robots;
 @Autowired AccountRepository accounts; @Autowired HouseRepository houses; @Autowired HouseMemberRepository members;
 @Autowired MqttSettings mqtt; @Autowired JwtService jwt; @Autowired MockMvc mvc; @Autowired JsonMapper json;
 static final Path STORAGE=temp();
 static Path temp(){try{return Files.createTempDirectory("manual-sync-").toRealPath();}catch(Exception e){throw new IllegalStateException(e);}}
 @DynamicPropertySource static void props(DynamicPropertyRegistry p){p.add("app.mapping.storage-root",()->STORAGE.toString());}
 Long owner,member,outsider,house,robot,map;
 MockMultipartFile file(String name,String value){return new MockMultipartFile(name,name,"application/octet-stream",value.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
 Long account(){var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName("Fixture");a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());return accounts.saveAndFlush(a).getAccountId();}
 void membership(Long id,MemberRole role){var m=new HouseMember();m.setHouse(houses.findById(house).orElseThrow());m.setAccount(accounts.findById(id).orElseThrow());m.setDisplayName("Fixture");m.setStatus(MemberStatus.ACTIVE);m.setRole(role);members.saveAndFlush(m);}
 @BeforeEach void setup(){
  owner=account();member=account();outsider=account();var h=new House();h.setOwnerAccount(accounts.findById(owner).orElseThrow());h.setHouseName("Offline");h.setStatus("ACTIVE");house=houses.saveAndFlush(h).getHouseId();membership(owner,MemberRole.OWNER);membership(member,MemberRole.MEMBER);
  map=mapping.importMap(owner,house,"Fixture map",file("pgmFile","P2\n10 10\n255\n"+"255 ".repeat(100)),file("mapYamlFile","image: map.pgm\nresolution: 1.0\norigin: [0,0,0]\nnegate: 0\noccupied_thresh: 0.65\nfree_thresh: 0.196\n"),file("endpointsYamlFile","map_id: fixture\nendpoints: {}\n"),file("zonesYamlFile","map_id: fixture\nzones: {}\n")).mapId();
  var r=new Robot();r.setHouse(h);r.setStatus("OFFLINE");r.setSerialNumber(UUID.randomUUID().toString());r.setCurrentMap(maps.findById(map).orElseThrow());robot=robots.saveAndFlush(r).getRobotId();mqtt.setRobotDatabaseId(robot);
 }
 @AfterEach void disable(){mqtt.setEnabled(false);}
 long version(){return sync.status(owner,house,robot).desiredVersion();}
 void fails(Runnable call,String code){assertThatThrownBy(call::run).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo(code));}
 Ack ack(Pending p,String status,Long applied,String error){return new Ack(robot,p.requestId(),p.configVersion(),applied,status,p.snapshotSha256(),error);}
 Pending request(){var s=sync.request(owner,house,robot);return sync.pendingForGateway(robot);}
 void applied(Pending p){sync.claim(robot,p.requestId());sync.acknowledge(robot,p.requestId(),ack(p,"APPLIED",p.configVersion(),null));}
 @Test void saveOnlyChangesVersionAndReadsAndNoOpsNeverSync(){
  assertThat(version()).isEqualTo(1);mapping.get(owner,house);sync.status(member,house,robot);assertThat(version()).isEqualTo(1);
  mapping.rename(owner,map,new MapWrite("Fixture map"));assertThat(version()).isEqualTo(1);
  mapping.rename(owner,map,new MapWrite("Renamed"));assertThat(version()).isEqualTo(2);
  var ep=mapping.addEndpoint(owner,map,new EndpointCreate("EP_A","A",EndpointType.WAYPOINT,"map",BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ZERO));assertThat(version()).isEqualTo(3);
  mapping.updateEndpoint(owner,map,ep.endpointId(),new EndpointWrite("A",EndpointType.WAYPOINT,"map",BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ZERO));assertThat(version()).isEqualTo(3);
  mapping.deleteEndpoint(owner,map,ep.endpointId());assertThat(version()).isEqualTo(4);
  var z=mapping.addZone(owner,map,new ZoneCreate("Z","Z",ZoneType.SPEED,"map",false,List.of(new Point(BigDecimal.ONE,BigDecimal.ONE),new Point(BigDecimal.TWO,BigDecimal.ONE),new Point(BigDecimal.TWO,BigDecimal.TWO))));assertThat(version()).isEqualTo(5);
  mapping.deleteZone(owner,map,z.zoneId());assertThat(version()).isEqualTo(6);
  assertThat(sync.pendingForGateway(robot)).isNull();assertThat(sync.notifications()).isEmpty();assertThat(sync.status(owner,house,robot).appliedVersion()).isNull();
 }
 @Test void manualRequestIsFrozenOfflineDurableAndDuplicateClickReusesIt(){
  var p=request();assertThat(sync.status(owner,house,robot).status()).isEqualTo("ROBOT_OFFLINE");assertThat(sync.request(owner,house,robot).requestId()).isEqualTo(p.requestId());
  var raw=sync.snapshot(robot,p.requestId());assertThat(ConfigurationDocuments.sha(raw)).isEqualTo(p.snapshotSha256());
  var data=json.readTree(raw);assertThat(data.path("configVersion").asLong()).isEqualTo(1);assertThat(data.path("configuration").path("map").path("imageSha256").asText()).hasSize(64);
  mapping.rename(owner,map,new MapWrite("Later"));assertThat(version()).isEqualTo(2);assertThat(sync.snapshot(robot,p.requestId())).isEqualTo(raw);
  applied(p);var s=sync.status(owner,house,robot);assertThat(s.appliedVersion()).isEqualTo(1);assertThat(s.desiredVersion()).isEqualTo(2);assertThat(s.status()).isEqualTo("PENDING_SYNC");
 }
 @Test void ackRequiresClaimAndIdentityAndDuplicateIsIdempotent(){
  var p=request();fails(()->sync.acknowledge(robot,p.requestId(),ack(p,"APPLIED",p.configVersion(),null)),"CONFIG_SYNC_ACK_MISMATCH");
  var wrong=new Ack(robot,p.requestId(),9L,9L,"APPLIED",p.snapshotSha256(),null);fails(()->sync.acknowledge(robot,p.requestId(),wrong),"CONFIG_SYNC_ACK_MISMATCH");
  applied(p);sync.acknowledge(robot,p.requestId(),ack(p,"APPLIED",p.configVersion(),null));assertThat(sync.status(owner,house,robot).status()).isEqualTo("APPLIED");
  fails(()->sync.acknowledge(robot,p.requestId(),ack(p,"SYNC_FAILED",p.configVersion(),"BAD")),"CONFIG_SYNC_ACK_CONFLICT");
  var next=request();assertThat(next.requestId()).isNotEqualTo(p.requestId());assertThat(next.configVersion()).isEqualTo(p.configVersion());
 }
 @Test void failuresPreserveActualAppliedVersionAndAllowManualRetry(){
  var first=request();applied(first);mapping.rename(owner,map,new MapWrite("New"));var p=request();sync.claim(robot,p.requestId());
  fails(()->sync.acknowledge(robot,p.requestId(),ack(p,"MAP_MISMATCH",p.configVersion(),"MAP_MISMATCH")),"CONFIG_APPLIED_VERSION_MISMATCH");
  sync.acknowledge(robot,p.requestId(),ack(p,"MAP_MISMATCH",1L,"MAP_MISMATCH"));
  var s=sync.status(owner,house,robot);assertThat(s.status()).isEqualTo("MAP_MISMATCH");assertThat(s.appliedVersion()).isEqualTo(1);assertThat(s.lastSyncError()).isEqualTo("MAP_MISMATCH");assertThat(s.lastSyncAt()).isNotNull();assertThat(s.pendingRequestId()).isNull();
  assertThat(request().requestId()).isNotEqualTo(p.requestId());
 }
 @Test void mapCannotBeDetachedWhileRobotAppliesFrozenSnapshot(){
  var p=request();sync.claim(robot,p.requestId());
  fails(()->mapping.deactivate(owner,map,new MapStatusWrite(MapLifecycleStatus.INACTIVE,true,true)),"MAP_ACTIVE_USAGE");
  applied(p);assertThat(sync.status(owner,house,robot).status()).isEqualTo("APPLIED");
 }
 @Test void lostLocalConsumerNeverKeepsReportingOldVersionAsApplied(){
  var first=request();applied(first);var next=request();sync.claim(robot,next.requestId());
  sync.acknowledge(robot,next.requestId(),ack(next,"MAP_MISMATCH",null,"MAP_MISMATCH"));
  var state=sync.status(owner,house,robot);assertThat(state.appliedVersion()).isNull();assertThat(state.lastSyncAt()).isNotNull();assertThat(state.status()).isEqualTo("MAP_MISMATCH");
 }
 @Test void deferredAndClaimFenceNeverInventApplication(){
  var p=request();sync.claim(robot,p.requestId());fails(()->sync.requireIdleConfiguration(robot),"CONFIG_SYNC_IN_PROGRESS");
  sync.acknowledge(robot,p.requestId(),ack(p,"DEFERRED",null,null));assertThat(sync.pendingForGateway(robot).status()).isEqualTo("DEFERRED");assertThat(sync.status(owner,house,robot).appliedVersion()).isNull();
 }
 @Test void userAndRobotAuthenticationAreSeparateAndScoped() throws Exception {
  String path="/api/houses/"+house+"/robots/"+robot+"/configuration";
  mvc.perform(get(path+"/status")).andExpect(status().isUnauthorized());
  mvc.perform(get(path+"/status").header("Authorization","Bearer "+jwt.issue(member))).andExpect(status().isOk());
  mvc.perform(post(path+"/sync").header("Authorization","Bearer "+jwt.issue(member))).andExpect(status().isForbidden());
  mvc.perform(get(path+"/status").header("Authorization","Bearer "+jwt.issue(outsider))).andExpect(status().isForbidden());
  mvc.perform(post(path+"/sync").header("Authorization","Bearer "+jwt.issue(owner))).andExpect(status().isAccepted()).andExpect(jsonPath("$.data.appliedVersion").isEmpty());
  String gateway="/api/gateway/robots/"+robot+"/configuration-sync/pending";
  mvc.perform(get(gateway)).andExpect(status().isUnauthorized());mvc.perform(get(gateway).header("X-Robot-Gateway-Key","wrong")).andExpect(status().isUnauthorized());
  mvc.perform(get(gateway).header("X-Robot-Gateway-Key","offline-config-key")).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("PENDING_SYNC"));
  mvc.perform(get("/api/gateway/robots/999999/configuration-sync/pending").header("X-Robot-Gateway-Key","offline-config-key")).andExpect(status().isForbidden());
 }
 @Autowired com.hsmibot.mission.repository.MissionRepository missions;
 @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
 @Test void activeMissionDefersAndFrozenMissionTargetsSurviveLaterSaves(){
  mapping.addEndpoint(owner,map,new EndpointCreate("EP_A","A",EndpointType.WAYPOINT,"map",BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ZERO));
  var p=request();applied(p);
  var mission=new com.hsmibot.mission.entity.Mission();mission.setRobot(robots.findById(robot).orElseThrow());mission.setMissionName("Fixture");mission.setStatus("RUNNING");mission.setExecutionSnapshot(Map.of());mission=missions.saveAndFlush(mission);
  Long id=mission.getMissionId();
  new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(tx->sync.freezeForNavigation(missions.findById(id).orElseThrow()));
  var ep=mapping.endpoints(owner,map).getFirst();mapping.updateEndpoint(owner,map,ep.endpointId(),new EndpointWrite("A",EndpointType.WAYPOINT,"map",BigDecimal.TWO,BigDecimal.TWO,BigDecimal.ZERO));
  var next=request();assertThat(sync.claim(robot,next.requestId()).status()).isEqualTo("DEFERRED");
  var frozen=missions.findById(id).orElseThrow();assertThat(((Number)sync.endpoint(frozen,"EP_A").get("x")).doubleValue()).isEqualTo(1.0);
  new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(tx->missions.findById(id).orElseThrow().setStatus("COMPLETED"));
  assertThat(sync.claim(robot,next.requestId()).status()).isEqualTo("SYNCING");
 }
 @Test void gatewayAckHttpValidatesBodyAndSavesActualResult() throws Exception {
  var p=request();String path="/api/gateway/robots/"+robot+"/configuration-sync/requests/"+p.requestId();
  mvc.perform(post(path+"/claim").header("X-Robot-Gateway-Key","offline-config-key").contentType("application/json").content("{}"))
    .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("SYNCING"));
  mvc.perform(get(path+"/snapshot").header("X-Robot-Gateway-Key","offline-config-key"))
    .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andExpect(jsonPath("$.requestId").value(p.requestId()));
  mvc.perform(post(path+"/ack").header("X-Robot-Gateway-Key","offline-config-key").contentType("application/json").content(json.writeValueAsString(ack(p,"APPLIED",p.configVersion(),null))))
    .andExpect(status().isOk()).andExpect(jsonPath("$.data.appliedVersion").value(p.configVersion()));
  assertThat(sync.status(owner,house,robot).status()).isEqualTo("APPLIED");
 }
 @Test void openApiJsonAndYamlExposeAuthenticatedContracts() throws Exception {
  var doc=json.readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
  assertThat(doc.path("paths").path("/api/houses/{houseId}/robots/{robotId}/configuration/sync").path("post").path("operationId").asText()).isEqualTo("requestRobotConfigurationSync");
  assertThat(doc.path("components").path("securitySchemes").has("robotGatewayKey")).isTrue();mvc.perform(get("/v3/api-docs.yaml")).andExpect(status().isOk());mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
 }
}
