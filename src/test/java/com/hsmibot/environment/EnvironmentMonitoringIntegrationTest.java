package com.hsmibot.environment;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.alert.engine.AlertCategory;
import com.hsmibot.alert.engine.AlertEngineService;
import com.hsmibot.alert.engine.AlertObservation;
import com.hsmibot.alert.engine.AlertSourceType;
import com.hsmibot.alert.engine.PoseHistoryService;
import com.hsmibot.alert.repository.AlertRecipientRepository;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.environment.entity.EnvironmentEpisode;
import com.hsmibot.environment.repository.EnvironmentEpisodeRepository;
import com.hsmibot.environment.service.EnvironmentMonitoringService;
import com.hsmibot.environment.service.EnvironmentMonitoringService.Reading;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.entity.Zone;
import com.hsmibot.mapping.repository.MapRepository;
import com.hsmibot.mapping.repository.ZoneRepository;
import com.hsmibot.realtime.StompDestinations;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.robot.service.RobotTelemetryService;
import com.hsmibot.workflow.mqtt.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.SubscribableChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * H2 + MockMvc + MQTT wire double: no broker socket and no robot process. Every time-based
 * assertion advances an explicit instant instead of sleeping.
 */
@SpringBootTest(properties={"app.robot.mqtt.enabled=false","app.schedule.enabled=false","app.auth.allow-account-header=false"})
@AutoConfigureMockMvc @ActiveProfiles("test")
class EnvironmentMonitoringIntegrationTest {
 @Autowired AccountRepository accounts; @Autowired HouseRepository houses; @Autowired HouseMemberRepository members;
 @Autowired RobotRepository robots; @Autowired SensorThresholdRepository thresholds;
 @Autowired MapRepository maps; @Autowired ZoneRepository zones;
 @Autowired PoseHistoryService poses;
 @Autowired AlertEngineService alertEngine;
 @Autowired com.hsmibot.alert.engine.ZoneResolverService zoneResolver;
 @Autowired @Qualifier("brokerChannel") SubscribableChannel broker;
 @Autowired EnvironmentEpisodeRepository episodes; @Autowired AlertRepository alerts;
 @Autowired AlertRecipientRepository recipients;
 @Autowired com.hsmibot.alert.repository.AlertObservationRepository observations;
 @Autowired com.hsmibot.alert.repository.AlertSeverityHistoryRepository severityHistory;
 @Autowired EnvironmentMonitoringService monitoring; @Autowired EnvironmentSettings settings;
 @Autowired RobotTelemetryService status; @Autowired MqttInbound inbound; @Autowired MqttContract contract;
 @Autowired MqttSettings mqtt; @Autowired MockMvc mvc; @Autowired JsonMapper json;
 @Autowired com.hsmibot.mission.repository.MissionRepository missions;
 @Autowired com.hsmibot.mission.repository.MissionEventRepository missionEvents;
 @Autowired com.hsmibot.alert.service.AlertDistributionService alertDistribution;
 @Autowired PlatformTransactionManager manager;
 @Autowired org.springframework.context.ApplicationEventPublisher applicationEvents;
 @Autowired com.hsmibot.house.service.HouseService houseService;
 @Autowired com.hsmibot.house.config.SensorCatalog sensorCatalog;
 @MockitoBean MqttWire wire;
 @MockitoBean com.hsmibot.media.service.MediaUploadRecovery uploadRecovery;
 Long owner,house,robot;
 final String boot="0123456789abcdef0123456789abcdef";
 final Instant t0=Instant.parse("2026-11-08T03:00:00Z");

 @BeforeEach void fixture(){
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName("Env owner");
   a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());owner=accounts.saveAndFlush(a).getAccountId();
   var h=new House();h.setOwnerAccount(a);h.setHouseName("Env house");h.setStatus("ACTIVE");house=houses.saveAndFlush(h).getHouseId();
   var m=new HouseMember();m.setHouse(h);m.setAccount(a);m.setRole(MemberRole.OWNER);m.setStatus(MemberStatus.ACTIVE);m.setDisplayName("Owner");members.save(m);
   var r=new Robot();r.setHouse(h);r.setStatus("OFFLINE");r.setSerialNumber(UUID.randomUUID().toString());robot=robots.saveAndFlush(r).getRobotId();
  });
  mqtt.setEnabled(true);mqtt.setRobotDatabaseId(robot);
  settings.setStaleSeconds(10);settings.setDebounce(Duration.ofSeconds(5));
  settings.setRecovery(Duration.ofSeconds(10));settings.setCooldown(Duration.ofSeconds(600));
  settings.setSensorOfflineEnabled(false);settings.setDefaultHysteresis(BigDecimal.ZERO);
  when(wire.ready()).thenReturn(true);
 }
 @AfterEach void disable(){mqtt.setEnabled(false);}

 void threshold(String metric,String unit,String warning,String critical,String hysteresis){
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var t=new SensorThreshold();t.setHouse(houses.findById(house).orElseThrow());t.setMetric(metric);t.setUnit(unit);
   t.setSensorType("MQ2");t.setWarningValue(new BigDecimal(warning));t.setCriticalValue(new BigDecimal(critical));
   t.setEnabled(true);if(hysteresis!=null)t.setHysteresisValue(new BigDecimal(hysteresis));
   thresholds.saveAndFlush(t);
  });
 }
 Reading humidity(String status,String value){
  return new Reading("HUMIDITY",status,value==null?null:new BigDecimal(value));
 }
 Reading smoke(String status,String value){
  return new Reading("SMOKE",status,value==null?null:new BigDecimal(value));
 }
 EnvironmentEpisode episode(){
  return episodes.findByHouseHouseIdAndRobotRobotIdAndMetricAndAnomalyType(house,robot,"HUMIDITY","HUMIDITY_HIGH").orElse(null);
 }
 /**
  * The H2 instance is shared by every method in the class and these services commit, so each
  * assertion counts only the alerts this fixture's House and robot produced. The dedupe key
  * carries both IDs, which keeps the filter off the lazy House association.
  */
 java.util.List<com.hsmibot.alert.entity.Alert> mine(String type){
  String prefix="environment:"+house+":"+robot+":";
  return alerts.findAll().stream()
   .filter(a->a.getDedupeKey()!=null && a.getDedupeKey().startsWith(prefix))
   .filter(a->type==null || type.equals(a.getAlertType())).toList();
 }
 long humidityAlerts(){ return mine("HUMIDITY_HIGH").size(); }
 @Test void changingThresholdRestartsPendingDebounceButIdenticalSaveDoesNot(){
  var previous = new java.util.LinkedHashMap<>(sensorCatalog.getMetrics());
  sensorCatalog.setMetrics(java.util.Map.of("HUMIDITY", new com.hsmibot.house.config.SensorCatalog.Metric("PERCENT", "DHT22", BigDecimal.ZERO, BigDecimal.valueOf(100))));
  try {
   var old = new com.hsmibot.house.dto.HouseDtos.ThresholdWrite(new BigDecimal("30"),new BigDecimal("60"),"PERCENT",true);
   houseService.threshold(owner,house,"HUMIDITY",old);
   monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0);
   houseService.threshold(owner,house,"HUMIDITY",old);
   assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.PENDING);
   var changed = new com.hsmibot.house.dto.HouseDtos.ThresholdWrite(new BigDecimal("35"),new BigDecimal("60"),"PERCENT",true);
   houseService.threshold(owner,house,"HUMIDITY",changed);
   assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.NORMAL);
   monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(5));
   assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.PENDING);
   assertThat(humidityAlerts()).isZero();
   monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(10));
   assertThat(humidityAlerts()).isEqualTo(1);
  } finally {sensorCatalog.setMetrics(previous);}
 }
 /** Lazy House/HouseMember associations need an open session. */
 Long houseOf(Long alertId){
  return new TransactionTemplate(manager).execute(tx->alerts.findById(alertId).orElseThrow().getHouse().getHouseId());
 }
 List<Long> recipientHouses(Long alertId){
  return new TransactionTemplate(manager).execute(tx->recipients.findAll().stream()
   .filter(r->r.getAlert().getAlertId().equals(alertId))
   .map(r->r.getHouseMember().getHouse().getHouseId()).toList());
 }
 static void await(BooleanSupplier until){
  for(int i=0;i<200;i++){ if(until.getAsBoolean()) return; try{Thread.sleep(25);}catch(InterruptedException e){Thread.currentThread().interrupt();return;} }
  throw new AssertionError("condition not reached");
 }

 String telemetry(String bootId,long sequence,String environment){
  String base="{\"schemaVersion\":2,\"type\":\"TELEMETRY\",\"robotId\":\"hsmibot\",\"bootId\":\""+bootId+"\",\"sequence\":"+sequence
   +",\"sentAt\":\"2026-11-08T03:00:00.250Z\",\"pose\":null,\"batteryMillivolts\":7500,\"navigation\":null}";
  return environment==null?base:base.substring(0,base.length()-1)+",\"environment\":"+environment+"}";
 }
 String sample(int ageMs,String mq2,String mq135,String temperature,String humidity){
  return "{\"ageMs\":"+ageMs+",\"mq2RawAdc\":"+mq2+",\"mq135RawAdc\":"+mq135
   +",\"temperatureC\":"+temperature+",\"humidityPct\":"+humidity+"}";
 }

 // ---------- Phase A/B: wire contract ----------

 @Test void telemetryWithoutEnvironmentStaysValidAndLeavesRobotStatusIntact(){
  assertThat(contract.telemetry(telemetry(boot,1,null).getBytes()).has("environment")).isFalse();
  inbound.accept(mqtt.telemetry(),telemetry(boot,1,null).getBytes(),false,0,wire);
  var view=status.status(owner,robot);
  assertThat(view.online()).isTrue();
  assertThat(view.batteryMillivolts()).isEqualTo(7500);
  assertThat(view.environment()).as("a payload that predates environment reports none, it does not fail").isNull();
 }

 @Test void telemetryPoseIsImmediatelyAvailableAtItsCaptureTime(){
  Instant sentAt=Instant.now().minusSeconds(1);
  String packet="""
    {"schemaVersion":2,"type":"TELEMETRY","robotId":"hsmibot","bootId":"%s","sequence":1,
     "sentAt":"%s","pose":{"frameId":"map","x":1.4,"y":-0.5,"yaw":0,"ageMs":350,"source":"ODOMETRY"},
     "batteryMillivolts":null,"navigation":null,
     "localization":{"status":"READY","startPose":"CONFIGURED","amcl":"ACTIVE","ageMs":20,"covariance":null}}
    """.formatted(boot,sentAt);

  inbound.accept(mqtt.telemetry(),packet.getBytes(),false,0,wire);

  Instant captureAt=sentAt.minusMillis(350);
  assertThat(poses.nearest(robot,captureAt)).hasValueSatisfying(pose->{
   assertThat(pose.at()).isEqualTo(captureAt);
   assertThat(pose.localizationReady()).isTrue();
   assertThat(pose.x()).isEqualTo(1.4);
   assertThat(pose.source()).isEqualTo("ODOMETRY");
  });
  assertThat(poses.nearest(robot,captureAt.minusMillis(1))).isEmpty();
 }

 @Test void alertsResolveCapturePointWhilePatrolZoneRemainsStableBetweenRooms() {
  Long[] zoneIds=new TransactionTemplate(manager).execute(tx->{
   var home=houses.findById(house).orElseThrow();
   var map=new RobotMap();
   map.setHouse(home);map.setMapName("Patrol rooms");map.setMapVersion("1");map.setRobotMapKey("rooms");
   map.setImageSha256("a".repeat(64));
   map.setFrameId("map");map.setOriginYaw(BigDecimal.ZERO);map.setBundleKey(UUID.randomUUID().toString());map.setStatus("READY");
   maps.saveAndFlush(map);
   home.setActiveMapId(map.getMapId());
   return new Long[]{room(map,"LIVING",0,1),room(map,"KITCHEN",1.024,2)};
  });
  Instant at=Instant.now().minusSeconds(3);
  roomPose(1,at,0.9,"READY");
  roomPose(2,at.plusMillis(500),0.99,"READY");
  await(()->status.status(owner,robot).currentZone()!=null
          && java.util.Objects.equals(status.status(owner,robot).currentZone().zoneId(),zoneIds[0]));
  roomPose(3,at.plusMillis(1000),1.012,"READY");
  assertThat(status.status(owner,robot).currentZone().zoneName()).isEqualTo("LIVING");
  roomPose(4,at.plusMillis(1500),1.03,"READY");
  roomPose(5,at.plusMillis(2000),1.10,"READY");
  await(()->status.status(owner,robot).currentZone()!=null
          && java.util.Objects.equals(status.status(owner,robot).currentZone().zoneId(),zoneIds[1]));
  assertThat(status.status(owner,robot).currentZone().zoneName()).isEqualTo("KITCHEN");
  var gapAt=at.plusMillis(1000);
  var gapPose=poses.nearest(robot,gapAt).orElseThrow();
  assertThat(new TransactionTemplate(manager).execute(tx->zoneResolver.resolve(house,robot,gapAt,gapPose))
          .locationStatus()).isEqualTo("UNNAMED");

  roomPose(6,at.plusMillis(2500),1.10,"UNVERIFIED");
  assertThat(status.status(owner,robot).currentZone()).isNull();
  assertThat(poses.nearest(robot,at.plusMillis(2500))).isEmpty();
  assertThat(robots.findById(robot).orElseThrow().getCurrentZoneId()).isNull();
 }

 @Test void delayedFireNotificationUsesCaptureRoomAfterRobotMoves() {
  String hash = "b".repeat(64);
  Long mapId = new TransactionTemplate(manager).execute(tx -> {
   var home = houses.findById(house).orElseThrow();
   var map = new RobotMap();
   map.setHouse(home); map.setMapName("Test rooms"); map.setMapVersion("1"); map.setRobotMapKey("test_rooms");
   map.setFrameId("map"); map.setOriginYaw(BigDecimal.ZERO); map.setBundleKey(UUID.randomUUID().toString());
   map.setStatus("READY"); map.setImageSha256(hash);
   maps.saveAndFlush(map);
   home.setActiveMapId(map.getMapId());
   room(map, "KITCHEN", 0, 1);
   room(map, "LIVING", 1.024, 2);
   return map.getMapId();
  });
  Instant capture = Instant.now().truncatedTo(ChronoUnit.MILLIS).minusSeconds(16);
  Long missionId = startMission(capture.minusSeconds(5));
  zoneResolver.track(robot, house, new PoseHistoryService.PoseSample(capture.minusMillis(1200), null, "test_rooms", 0.5, 0.5, 0, true, hash));
  zoneResolver.track(robot, house, new PoseHistoryService.PoseSample(capture.minusMillis(600), null, "test_rooms", 0.5, 0.5, 0, true, hash));
  zoneResolver.track(robot, house, new PoseHistoryService.PoseSample(capture.plusSeconds(1), null, "test_rooms", 1.5, 0.5, 0, true, hash));
  zoneResolver.track(robot, house, new PoseHistoryService.PoseSample(capture.plusSeconds(2), null, "test_rooms", 1.5, 0.5, 0, true, hash));
  poses.record(robot, new PoseHistoryService.PoseSample(capture.minusMillis(600), null, "test_rooms", 0.5, 0.5, 0, true, hash, "ODOMETRY"));
  poses.record(robot, new PoseHistoryService.PoseSample(capture.plusSeconds(2), null, "test_rooms", 1.5, 0.5, 0, true, hash));
  new TransactionTemplate(manager).executeWithoutResult(tx -> {
   var mission = missions.findById(missionId).orElseThrow();
   var completedAt = capture.plusSeconds(3);
   mission.setStatus("COMPLETED");
   mission.setCompletedAt(java.time.LocalDateTime.ofInstant(completedAt, java.time.ZoneOffset.UTC));
   applicationEvents.publishEvent(new com.hsmibot.mission.execution.MissionWindowChanged(robot, missionId,
           mission.getStartedAt().toInstant(java.time.ZoneOffset.UTC), completedAt));
  });

  threshold("LPG_PPM", "PPM", "1000", "2000", "100");
  threshold("AIR_QUALITY_PPM", "PPM", "500", "1000", "100");
  for (Instant sampleAt : List.of(capture.minusSeconds(6), capture)) {
   monitoring.evaluate(robot, List.of(
           new Reading("LPG_PPM", "LIVE", new BigDecimal("2100"), sampleAt),
           new Reading("AIR_QUALITY_PPM", "LIVE", new BigDecimal("600"), sampleAt)), sampleAt);
  }
  assertThat(mine("AIR_QUALITY_WARNING")).singleElement().satisfies(envAlert ->
          assertThat(envAlert.getMessage()).contains("Nguy cơ môi trường bất thường", "2100", "600"));

  var result = alertEngine.accept(new AlertObservation(AlertCategory.FIRE_SAFETY, AlertSourceType.AI_FIRE,
          robot, house, UUID.randomUUID().toString(), capture, "FIRE", "Fire", "Fire observed",
          0.99, null, null, null, List.of(), null, null, null));

  assertThat(result.zoneNameSnapshot()).isEqualTo("KITCHEN");
  var alert = alerts.findById(result.alertId()).orElseThrow();
  assertThat(alert.getMapId()).isEqualTo(mapId);
  assertThat(alert.getPositionX()).isEqualByComparingTo("0.5");
  assertThat(alert.getPoseTimestamp()).isEqualTo(capture.minusMillis(600));
  assertThat(alert.getLocationSource()).isEqualTo("ODOMETRY");
  assertThat(alert.getSeverity()).isEqualTo("CRITICAL");
  assertThat(alert.getMessage()).contains("KITCHEN", "Propane tương đương 2100 ppm", "CO₂ tương đương 600 ppm").doesNotContain("LIVING");
  assertThat(recipients.findByAlertAlertId(result.alertId())).singleElement().satisfies(recipient ->
          assertThat(recipient.getLocationSnapshot().getZoneName()).isEqualTo("KITCHEN"));

  var missionAlertId = new TransactionTemplate(manager).execute(tx -> {
   var event = new com.hsmibot.mission.entity.MissionEvent();
   var mission = missions.findById(missionId).orElseThrow();
   event.setMission(mission);
   event.setRobot(mission.getRobot());
   event.setSource("MISSION");
   event.setEventType("PUSH_ALERT");
   event.setSeverity("WARNING");
   event.setTitle("Workflow alert");
   event.setOccurredAt(java.time.LocalDateTime.ofInstant(capture, java.time.ZoneOffset.UTC));
   missionEvents.saveAndFlush(event);
   return alertDistribution.distributeMissionEvent(event).alertId();
  });
  var missionAlert = alerts.findById(missionAlertId).orElseThrow();
  assertThat(missionAlert.getZoneNameSnapshot()).isEqualTo("KITCHEN");
  assertThat(missionAlert.getPositionX()).isEqualByComparingTo("0.5");
  assertThat(recipients.findByAlertAlertId(missionAlertId)).singleElement().satisfies(recipient ->
          assertThat(recipient.getLocationSnapshot().getZoneName()).isEqualTo("KITCHEN"));
 }

 private Long startMission(Instant from) {
  return new TransactionTemplate(manager).execute(tx -> {
   var mission = new com.hsmibot.mission.entity.Mission();
   mission.setRobot(robots.findById(robot).orElseThrow());
   mission.setMissionName("Capture-time test mission");
   mission.setMissionType("WORKFLOW");
   mission.setTriggerType("MANUAL");
   mission.setStatus("RUNNING");
   mission.setCreatedAt(java.time.LocalDateTime.ofInstant(from, java.time.ZoneOffset.UTC));
   mission.setStartedAt(mission.getCreatedAt());
   Long id = missions.saveAndFlush(mission).getMissionId();
   applicationEvents.publishEvent(new com.hsmibot.mission.execution.MissionWindowChanged(robot,id,from,null));
   return id;
  });
 }

 private Long room(RobotMap map,String name,double left,double right) {
  var zone=new Zone();
  zone.setMap(map);zone.setZoneKey(name);zone.setZoneName(name);zone.setZoneType("FREE_SPEED");
  zone.setStatus("ACTIVE");zone.setFrameId("map");
  zone.setBoundaryData(json.writeValueAsString(List.of(
          java.util.Map.of("x",left,"y",0),java.util.Map.of("x",right,"y",0),
          java.util.Map.of("x",right,"y",1),java.util.Map.of("x",left,"y",1))));
  return zones.saveAndFlush(zone).getZoneId();
 }

 private void roomPose(long sequence,Instant at,double x,String readiness) {
  var wireMessage=json.readTree("""
          {"schemaVersion":2,"type":"TELEMETRY","robotId":"hsmibot","bootId":"%s","sequence":%d,
           "sentAt":"%s","pose":{"frameId":"map","x":0,"y":0.5,"yaw":0,"ageMs":0},
           "batteryMillivolts":null,"navigation":null,
           "mode":{"mode":"NAVIGATION","state":"ACTIVE","activeMap":"rooms","activeMapSha256":"%s",
                   "previousMap":null,"maps":["rooms"],"lastRequestId":null,"lastResult":null,"ageMs":0},
           "localization":{"status":"%s","startPose":"CONFIGURED","amcl":"ACTIVE","ageMs":0,"covariance":null}}
          """.formatted(boot,sequence,at,"a".repeat(64),readiness));
  ((tools.jackson.databind.node.ObjectNode)wireMessage.path("pose")).put("x",x);
  inbound.accept(mqtt.telemetry(),json.writeValueAsBytes(wireMessage),false,0,wire);
 }

 @Test void aValidEnvironmentSampleIsLivePerSensorWithItsOwnMetricAndUnit(){
  inbound.accept(mqtt.telemetry(),telemetry(boot,1,sample(420,"213","198","27.4","61.0")).getBytes(),false,0,wire);
  var env=status.status(owner,robot).environment();
  assertThat(env).isNotNull();
  assertThat(env.sampleAgeMs()).isEqualTo(420);
  assertThat(env.mq2RawAdc().status()).isEqualTo("LIVE");
  assertThat(env.mq2RawAdc().value()).isEqualByComparingTo("213");
  assertThat(env.mq2RawAdc().unit()).isEqualTo("ADC_COUNT");
  assertThat(env.mq2RawAdc().metric()).isEqualTo("SMOKE");
  assertThat(env.mq135RawAdc().metric()).isEqualTo("AIR_QUALITY");
  assertThat(env.mq135RawAdc().unit()).isEqualTo("ADC_COUNT");
  assertThat(env.temperatureC().value()).isEqualByComparingTo("27.4");
  assertThat(env.temperatureC().unit()).isEqualTo("CELSIUS");
  assertThat(env.humidityPct().unit()).isEqualTo("PERCENT");
  assertThat(env.mq2RawAdc().ageMs()).isGreaterThanOrEqualTo(420);
 }

 @Test void verifiedPropaneUpperThresholdIsImmediateAndReportsHigh(){
  houseService.threshold(owner, house, "LPG_PPM", new com.hsmibot.house.dto.HouseDtos.ThresholdWrite(
          new BigDecimal("1000"), new BigDecimal("2000"), "PPM", true, new BigDecimal("100")));
  threshold("SMOKE", "ADC_COUNT", "300", "600", null);
  String env = """
          {"ageMs":0,"mq2RawAdc":750,"mq135RawAdc":180,"temperatureC":null,"humidityPct":null,
           "mq2":{"gas":"PROPANE_EQ","calibrationStatus":"CALIBRATED","measurementStatus":"READY","ppm":2000,"rsOverR0":1.2}}
          """;
  Instant now = Instant.now();
  String displayOnly = env.replace("CALIBRATED", "READY").replace("\"ppm\":2000", "\"ppm\":2500");
  var unverified = telemetry(boot, 1, displayOnly).replace("2026-11-08T03:00:00.250Z", now.minusMillis(500).toString());
  inbound.accept(mqtt.telemetry(), unverified.getBytes(), false, 0, wire);
  var latest = telemetry(boot, 2, env).replace("2026-11-08T03:00:00.250Z", now.toString());
  inbound.accept(mqtt.telemetry(), latest.getBytes(), false, 0, wire);
  await(() -> mine("GAS_LEAK_SUSPECTED").size() == 1);
  var alert = mine("GAS_LEAK_SUSPECTED").getFirst();
  assertThat(alert.getSeverity()).isEqualTo("HIGH");
  assertThat(alert.getCategory()).isEqualTo("ENVIRONMENTAL");
  assertThat(mine("SMOKE_DETECTED")).isEmpty();
  assertThat(observations.findByAlertAlertIdOrderByObservedAtAsc(alert.getAlertId())).singleElement()
          .satisfies(observation -> {
           assertThat(observation.getUnit()).isEqualTo("PPM");
           assertThat(observation.getObservedValue()).isEqualByComparingTo("2000");
           assertThat(observation.getThresholdValue()).isEqualByComparingTo("1000");
          });
 }

 @Test void propaneNeedsNewSamplesAndMaintainsHighSeverityThroughRecovery(){
  threshold("LPG_PPM", "PPM", "1000", "2000", "100");
  gasReading(t0, t0, "1000");
  gasReading(t0.plusSeconds(6), t0.plusMillis(1), "1000");
  assertThat(mine("GAS_LEAK_SUSPECTED")).isEmpty();
  gasReading(t0.plusSeconds(6), t0.plusSeconds(6), "1000");
  var alert = mine("GAS_LEAK_SUSPECTED").getFirst();
  assertThat(alert.getSeverity()).isEqualTo("HIGH");
  var recipient = recipients.findByAlertAlertIdAndHouseMemberAccountAccountId(alert.getAlertId(), owner).orElseThrow();
  new TransactionTemplate(manager).executeWithoutResult(tx ->
          recipients.updateReadAt(recipient.getAlertRecipientId(), java.time.LocalDateTime.now()));
  gasReading(t0.plusSeconds(7), t0.plusSeconds(7), "2001");
  assertThat(mine("GAS_LEAK_SUSPECTED")).singleElement().satisfies(updated -> {
   assertThat(updated.getAlertId()).isEqualTo(alert.getAlertId());
   assertThat(updated.getSeverity()).isEqualTo("HIGH");
  });
  assertThat(severityHistory.findByAlertAlertIdOrderByChangedAtAsc(alert.getAlertId())).hasSize(1);
  assertThat(recipients.findByAlertAlertIdAndHouseMemberAccountAccountId(alert.getAlertId(), owner)
          .orElseThrow().getReadAt()).isNotNull();
  gasReading(t0.plusSeconds(8), t0.plusSeconds(8), "950");
  gasReading(t0.plusSeconds(10), t0.plusSeconds(10), "899");
  gasReading(t0.plusSeconds(15), null, null);
  gasReading(t0.plusSeconds(18), t0.plusSeconds(18), "850");
  gasReading(t0.plusSeconds(28), t0.plusSeconds(18), "850");
  assertThat(alerts.findById(alert.getAlertId()).orElseThrow().getStatus()).isEqualTo("OPEN");
  gasReading(t0.plusSeconds(28), t0.plusSeconds(28), "850");
  assertThat(alerts.findById(alert.getAlertId()).orElseThrow().getStatus()).isEqualTo("RESOLVED");
  gasReading(t0.plusSeconds(29), t0.plusSeconds(29), "2500");
  assertThat(mine("GAS_LEAK_SUSPECTED")).hasSize(1);
 }

 @Test void saturatedSignalAlertsOnceWithoutCreatingGasOrSmokeHazard(){
  threshold("SMOKE", "ADC_COUNT", "300", "600", null);
  threshold("LPG_PPM", "PPM", "1000", "2000", null);
  for (int second = 0; second < 3; second++) {
   var at = t0.plusSeconds(second);
   monitoring.evaluate(robot, List.of(new Reading("SMOKE", "SATURATED", BigDecimal.valueOf(1023), at)), at);
  }
  assertThat(mine("GAS_LEAK_SUSPECTED")).isEmpty();
  assertThat(mine("SMOKE_DETECTED")).isEmpty();
  assertThat(mine("ENVIRONMENT_SENSOR_SATURATED")).hasSize(1);
 }

 @Test void gasAlertPublishesZoneAndRecoveryToTheHouseTopic() throws Exception {
  threshold("LPG_PPM", "PPM", "1000", "2000", "100");
  Long mapId = new TransactionTemplate(manager).execute(tx -> {
   var home = houses.findById(house).orElseThrow();
   var map = new RobotMap();
   map.setHouse(home);
   map.setMapName("Environment test map");
   map.setMapVersion("1");
   map.setRobotMapKey("environment_fixture");
   map.setImageSha256("c".repeat(64));
   map.setFrameId("map");
   map.setOriginYaw(BigDecimal.ZERO);
   map.setBundleKey(UUID.randomUUID().toString());
   map.setStatus("READY");
   maps.saveAndFlush(map);
   home.setActiveMapId(map.getMapId());
   var kitchen = new Zone();
   kitchen.setMap(map);
   kitchen.setZoneKey("ZONE_KITCHEN");
   kitchen.setZoneName("Nhà bếp");
   kitchen.setZoneType("KEEP_OUT");
   kitchen.setFrameId("map");
   kitchen.setStatus("ACTIVE");
   kitchen.setBoundaryData("""
           [{"x":0,"y":0},{"x":4,"y":0},{"x":4,"y":4},{"x":0,"y":4}]
           """);
   zones.saveAndFlush(kitchen);
   return map.getMapId();
  });
  var start = Instant.now().truncatedTo(ChronoUnit.MILLIS);
  startMission(start.minusSeconds(1));
  var pose = new PoseHistoryService.PoseSample(start.plusSeconds(4), mapId,
          "environment_fixture", 2, 2, 0, true, "c".repeat(64));
  zoneResolver.track(robot, house, pose);
  poses.record(robot, pose);
  var messages = new LinkedBlockingQueue<byte[]>();
  String topic = StompDestinations.topic(house, StompDestinations.ALERTS);
  MessageHandler capture = message -> {
   if (topic.equals(message.getHeaders().get(SimpMessageHeaderAccessor.DESTINATION_HEADER))
           && message.getPayload() instanceof byte[] payload) messages.add(payload);
  };
  assertThat(broker.subscribe(capture)).isTrue();
  try {
   gasReading(start, start, "1100");
   gasReading(start.plusSeconds(5), start.plusSeconds(5), "1100");
   byte[] createdMessage = messages.poll(3, TimeUnit.SECONDS);
   assertThat(createdMessage).isNotNull();
   var created = json.readTree(createdMessage);
   assertThat(created.path("eventType").asText()).isEqualTo("alert.created");
   assertThat(created.path("houseId").asLong()).isEqualTo(house);
   assertThat(created.path("robotId").asLong()).isEqualTo(robot);
   var createdData = created.path("data");
   long alertId = createdData.path("alertId").asLong();
   assertThat(createdData.path("severity").asText()).isEqualTo("HIGH");
   assertThat(createdData.path("locationStatus").asText()).isEqualTo("RESOLVED");
   assertThat(createdData.path("zoneNameSnapshot").asText()).isEqualTo("Nhà bếp");
   assertThat(createdData.path("mapHash").asText()).isEqualTo("c".repeat(64));
   assertThat(createdData.path("eventAt").asText()).isEqualTo(start.plusSeconds(5).toString());
   assertThat(createdData.path("locationResolvedAt").asText()).isNotBlank();

   gasReading(start.plusSeconds(7), start.plusSeconds(7), "850");
   gasReading(start.plusSeconds(12), start.plusSeconds(12), "850");
   gasReading(start.plusSeconds(17), start.plusSeconds(17), "850");
   byte[] resolvedMessage = messages.poll(3, TimeUnit.SECONDS);
   assertThat(resolvedMessage).isNotNull();
   var resolved = json.readTree(resolvedMessage);
   assertThat(resolved.path("eventType").asText()).isEqualTo("alert.updated");
   assertThat(resolved.path("data").path("alertId").asLong()).isEqualTo(alertId);
   assertThat(resolved.path("data").path("reason").asText()).isEqualTo("RESOLVED");
   assertThat(resolved.path("data").path("status").asText()).isEqualTo("RESOLVED");
   assertThat(resolved.path("data").path("zoneNameSnapshot").asText()).isEqualTo("Nhà bếp");
  } finally {
   broker.unsubscribe(capture);
  }
 }

 private void gasReading(Instant now, Instant sampledAt, String ppm) {
  monitoring.evaluate(robot, List.of(new Reading("LPG_PPM", ppm == null ? "UNAVAILABLE" : "LIVE",
          ppm == null ? null : new BigDecimal(ppm), sampledAt)), now);
 }

 @Test void aNullSensorIsUnavailableAndIsNeverReportedAsZero(){
  inbound.accept(mqtt.telemetry(),telemetry(boot,1,sample(100,"213","198","null","null")).getBytes(),false,0,wire);
  var env=status.status(owner,robot).environment();
  assertThat(env.temperatureC().status()).isEqualTo("UNAVAILABLE");
  assertThat(env.temperatureC().value()).isNull();
  assertThat(env.temperatureC().ageMs()).isNull();
  assertThat(env.humidityPct().status()).isEqualTo("UNAVAILABLE");
  assertThat(env.mq2RawAdc().status()).as("one dead sensor does not hide the others").isEqualTo("LIVE");
 }

 @Test void anEnvironmentlessSampleAfterOneWithSensorsMarksEverySensorUnavailable(){
  inbound.accept(mqtt.telemetry(),telemetry(boot,1,sample(100,"213","198","27.4","61.0")).getBytes(),false,0,wire);
  inbound.accept(mqtt.telemetry(),telemetry(boot,2,"null").getBytes(),false,0,wire);
  var env=status.status(owner,robot).environment();
  assertThat(env.sampleAgeMs()).isNull();
  assertThat(List.of(env.mq2RawAdc().status(),env.mq135RawAdc().status(),env.temperatureC().status(),env.humidityPct().status()))
   .containsOnly("UNAVAILABLE");
 }

 @Test void strictContractRejectsEnvironmentShapeAndRangeErrors(){
  var valid=telemetry(boot,1,sample(420,"213","198","27.4","61.0"));
  assertThat(contract.telemetry(valid.getBytes()).path("environment").path("mq2RawAdc").asInt()).isEqualTo(213);
  assertThat(contract.telemetry(telemetry(boot,1,"null").getBytes()).path("environment").isNull()).isTrue();
  for(String bad:List.of(
    valid.replace("\"ageMs\":420","\"ageMs\":-1"),
    valid.replace("\"ageMs\":420","\"ageMs\":60001"),
    valid.replace("\"ageMs\":420","\"ageMs\":null"),
    valid.replace("\"mq2RawAdc\":213","\"mq2RawAdc\":65536"),
    valid.replace("\"mq2RawAdc\":213","\"mq2RawAdc\":-1"),
    valid.replace("\"mq2RawAdc\":213","\"mq2RawAdc\":\"213\""),
    valid.replace("\"mq2RawAdc\":213","\"mq2RawAdc\":21.5"),
    valid.replace("\"temperatureC\":27.4","\"temperatureC\":151"),
    valid.replace("\"humidityPct\":61.0","\"humidityPct\":101"),
    valid.replace("\"humidityPct\":61.0}","\"humidityPct\":61.0,\"extra\":1}"),
    valid.replace(",\"humidityPct\":61.0",""),
    valid.replace("\"environment\":{","\"environment\":[{")+"]"))
   assertThatThrownBy(()->contract.telemetry(bad.getBytes())).as(bad).isInstanceOf(com.hsmibot.common.api.ApiException.class);
 }

 @Test void duplicateAndOutOfOrderSamplesDoNotReplaceTheLatestEnvironment(){
  inbound.accept(mqtt.telemetry(),telemetry(boot,5,sample(100,"213","198","27.4","61.0")).getBytes(),false,0,wire);
  inbound.accept(mqtt.telemetry(),telemetry(boot,5,sample(100,"999","198","27.4","61.0")).getBytes(),false,0,wire);
  inbound.accept(mqtt.telemetry(),telemetry(boot,2,sample(100,"888","198","27.4","61.0")).getBytes(),false,0,wire);
  assertThat(status.status(owner,robot).environment().mq2RawAdc().value()).isEqualByComparingTo("213");
  // A restarted robot has a new bootId, so its sequence 1 is newer, not a replay.
  inbound.accept(mqtt.telemetry(),telemetry("f".repeat(32),1,sample(100,"314","198","27.4","61.0")).getBytes(),false,0,wire);
  assertThat(status.status(owner,robot).environment().mq2RawAdc().value()).isEqualByComparingTo("314");
 }

 @Test void aSampleOlderThanTheStaleWindowIsStaleNotNormal(){
  settings.setStaleSeconds(1);
  inbound.accept(mqtt.telemetry(),telemetry(boot,1,sample(5000,"213","198","27.4","61.0")).getBytes(),false,0,wire);
  var env=status.status(owner,robot).environment();
  assertThat(env.mq2RawAdc().status()).isEqualTo("STALE");
  assertThat(env.mq2RawAdc().value()).as("a stale reading is still shown, it is just not judged").isEqualByComparingTo("213");
 }

 @Test void theBackendSweepTurnsAnUnrefreshedSampleStaleWithoutAnyNewTelemetry(){
  settings.setStaleSeconds(1);
  inbound.accept(mqtt.telemetry(),telemetry(boot,1,sample(0,"213","198","27.4","61.0")).getBytes(),false,0,wire);
  assertThat(status.status(owner,robot).environment().mq2RawAdc().status()).isEqualTo("LIVE");
  // No MQTT callback happens again; only the Backend clock moves the sample past the window.
  await(()->"STALE".equals(status.status(owner,robot).environment().mq2RawAdc().status()));
  status.sweep();
  assertThat(status.status(owner,robot).environment().mq2RawAdc().status()).isEqualTo("STALE");
 }

 // ---------- Phase C: alert state machine ----------

 @Test void anUnconfiguredMetricIsDisplayedButNeverJudged(){
  monitoring.evaluate(robot,List.of(humidity("LIVE","900")),t0);
  monitoring.evaluate(robot,List.of(humidity("LIVE","900")),t0.plusSeconds(60));
  assertThat(episode()).as("no enabled threshold means no episode and no invented hazard").isNull();
  assertThat(humidityAlerts()).isZero();
 }

 @Test void aThresholdWithTheWrongUnitIsNotJudgedEither(){
  threshold("HUMIDITY","CELSIUS","30","60",null);
  monitoring.evaluate(robot,List.of(humidity("LIVE","50")),t0);
  monitoring.evaluate(robot,List.of(humidity("LIVE","50")),t0.plusSeconds(60));
  assertThat(episode()).isNull();
 }

 @Test void aBreachMustSurviveTheDebounceWindowBeforeItNotifies(){
  threshold("HUMIDITY","PERCENT","30","60",null);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0);
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.PENDING);
  assertThat(humidityAlerts()).as("no notification inside the debounce window").isZero();
  monitoring.evaluate(robot,List.of(humidity("LIVE","42")),t0.plusSeconds(4));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.PENDING);
  assertThat(humidityAlerts()).isZero();
  monitoring.evaluate(robot,List.of(humidity("LIVE","45")),t0.plusSeconds(5));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.ACTIVE);
  assertThat(episode().getSeverity()).isEqualTo("HIGH");
  assertThat(humidityAlerts()).isEqualTo(1);
  var alert=mine("HUMIDITY_HIGH").getFirst();
  assertThat(houseOf(alert.getAlertId())).isEqualTo(house);
  assertThat(recipients.countByAlertAlertId(alert.getAlertId())).as("the owner receives it").isEqualTo(1);
 }

 @Test void aBreachThatClearsInsideTheDebounceWindowNeverNotifies(){
  threshold("HUMIDITY","PERCENT","30","60",null);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0);
  monitoring.evaluate(robot,List.of(humidity("LIVE","10")),t0.plusSeconds(2));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.NORMAL);
  monitoring.evaluate(robot,List.of(humidity("LIVE","10")),t0.plusSeconds(60));
  assertThat(humidityAlerts()).isZero();
 }

 @Test void aSustainedBreachNotifiesOnceNotOncePerSample(){
  threshold("HUMIDITY","PERCENT","30","60",null);
  for(int second=0;second<=120;second+=2) monitoring.evaluate(robot,List.of(humidity("LIVE","50")),t0.plusSeconds(second));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.ACTIVE);
  assertThat(humidityAlerts()).as("61 abnormal samples, one notification").isEqualTo(1);
 }

 @Test void risingSeverityDuringAnEpisodeDoesNotBuyAnExtraNotification(){
  threshold("HUMIDITY","PERCENT","30","60",null);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(5));
  assertThat(episode().getSeverity()).isEqualTo("HIGH");
  monitoring.evaluate(robot,List.of(humidity("LIVE","90")),t0.plusSeconds(7));
  assertThat(episode().getSeverity()).as("severity follows the reading").isEqualTo("CRITICAL");
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.ACTIVE);
  assertThat(humidityAlerts()).as("severity is not part of the cooldown key").isEqualTo(1);
 }

 @Test void recoveryNeedsTheHysteresisBandHeldForTheRecoveryDuration(){
  threshold("HUMIDITY","PERCENT","30","60","5");
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(5));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.ACTIVE);
  // 28 is below the 30 warning but still inside the 25..30 hysteresis band: not a recovery.
  monitoring.evaluate(robot,List.of(humidity("LIVE","28")),t0.plusSeconds(6));
  assertThat(episode().getRecoverySince()).isNull();
  monitoring.evaluate(robot,List.of(humidity("LIVE","20")),t0.plusSeconds(7));
  assertThat(episode().getRecoverySince()).isNotNull();
  monitoring.evaluate(robot,List.of(humidity("LIVE","20")),t0.plusSeconds(16));
  assertThat(episode().getState()).as("the recovery window is not over yet").isEqualTo(EnvironmentEpisode.ACTIVE);
  monitoring.evaluate(robot,List.of(humidity("LIVE","20")),t0.plusSeconds(17));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.RECOVERED);
  assertThat(episode().getClosedAt()).isNotNull();
  assertThat(alerts.findById(episode().getAlertId()).orElseThrow().getStatus()).isEqualTo("RESOLVED");
 }

 @Test void aBreachInterruptingTheRecoveryWindowRestartsIt(){
  threshold("HUMIDITY","PERCENT","30","60",null);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(5));
  monitoring.evaluate(robot,List.of(humidity("LIVE","10")),t0.plusSeconds(6));
  assertThat(episode().getRecoverySince()).isNotNull();
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(10));
  assertThat(episode().getRecoverySince()).isNull();
  monitoring.evaluate(robot,List.of(humidity("LIVE","10")),t0.plusSeconds(20));
  monitoring.evaluate(robot,List.of(humidity("LIVE","10")),t0.plusSeconds(29));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.ACTIVE);
  monitoring.evaluate(robot,List.of(humidity("LIVE","10")),t0.plusSeconds(31));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.RECOVERED);
 }

 @Test void staleAndUnavailableDataNeitherActivatesNorConfirmsRecovery(){
  threshold("HUMIDITY","PERCENT","30","60",null);
  monitoring.evaluate(robot,List.of(humidity("STALE","900")),t0);
  monitoring.evaluate(robot,List.of(humidity("UNAVAILABLE",null)),t0.plusSeconds(30));
  assertThat(episode()).as("non-measured data never opens an episode").isNull();
  assertThat(humidityAlerts()).isZero();

  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(60));
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(65));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.ACTIVE);
  monitoring.evaluate(robot,List.of(humidity("LIVE","10")),t0.plusSeconds(66));
  assertThat(episode().getRecoverySince()).isNotNull();
  // A sensor that goes silent must not be read as "the hazard is over".
  monitoring.evaluate(robot,List.of(humidity("UNAVAILABLE",null)),t0.plusSeconds(67));
  assertThat(episode().getRecoverySince()).isNull();
  monitoring.evaluate(robot,List.of(humidity("STALE","10")),t0.plusSeconds(200));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.ACTIVE);
 }

 @Test void aRecurrenceInsideTheCooldownIsActiveWithoutASecondNotification(){
  threshold("HUMIDITY","PERCENT","30","60",null);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(5));
  monitoring.evaluate(robot,List.of(humidity("LIVE","10")),t0.plusSeconds(6));
  monitoring.evaluate(robot,List.of(humidity("LIVE","10")),t0.plusSeconds(17));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.RECOVERED);
  assertThat(humidityAlerts()).isEqualTo(1);
  // Second episode, 100 s after the notification: the cooldown is 600 s.
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(100));
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(106));
  assertThat(episode().getState()).as("the user still sees ACTIVE").isEqualTo(EnvironmentEpisode.ACTIVE);
  assertThat(humidityAlerts()).as("but no duplicate notification").isEqualTo(1);
  // Third episode, past the cooldown.
  monitoring.evaluate(robot,List.of(humidity("LIVE","10")),t0.plusSeconds(700));
  monitoring.evaluate(robot,List.of(humidity("LIVE","10")),t0.plusSeconds(712));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.RECOVERED);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(800));
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(806));
  assertThat(humidityAlerts()).as("past the cooldown a new episode notifies again").isEqualTo(2);
 }

 @Test void episodeAndCooldownStateSurviveARestartAndDoNotResendTheNotification(){
  threshold("HUMIDITY","PERCENT","30","60",null);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(5));
  assertThat(humidityAlerts()).isEqualTo(1);
  Long alertId=episode().getAlertId();
  // Nothing about the state machine lives in memory: a restarted Backend reads this row back.
  var persisted=episode();
  assertThat(persisted.getLastNotifiedAt()).isNotNull();
  assertThat(persisted.getEpisodeSeq()).isEqualTo(1);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(30));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.ACTIVE);
  assertThat(episode().getAlertId()).isEqualTo(alertId);
  assertThat(humidityAlerts()).as("a restart inside an ACTIVE episode does not re-notify").isEqualTo(1);
 }

 @Test void twoSensorsBreachingKeepSeparateEpisodesAndSeparateAlerts(){
  threshold("HUMIDITY","PERCENT","30","60",null);
  threshold("TEMPERATURE","CELSIUS","4","6",null);
  var readings=List.of(humidity("LIVE","40"),new Reading("TEMPERATURE","LIVE",new BigDecimal("5")));
  monitoring.evaluate(robot,readings,t0);
  monitoring.evaluate(robot,readings,t0.plusSeconds(5));
  assertThat(monitoring.episodes(house,robot)).hasSize(2);
  assertThat(monitoring.episodes(house,robot)).allMatch(e->EnvironmentEpisode.ACTIVE.equals(e.getState()));
  assertThat(mine("TEMPERATURE_HIGH").size()).isEqualTo(1);
  assertThat(humidityAlerts()).isEqualTo(1);
 }

 @Test void theGlobalAlertCooldownIsNotConsultedAndNotChanged(){
  threshold("HUMIDITY","PERCENT","30","60",null);
  threshold("TEMPERATURE","CELSIUS","4","6",null);
  // Two different sensors inside the global 5-minute window: environment rate limiting is per sensor.
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(5));
  monitoring.evaluate(robot,List.of(new Reading("TEMPERATURE","LIVE",new BigDecimal("5"))),t0.plusSeconds(10));
  monitoring.evaluate(robot,List.of(new Reading("TEMPERATURE","LIVE",new BigDecimal("5"))),t0.plusSeconds(16));
  assertThat(humidityAlerts()).isEqualTo(1);
  assertThat(mine("TEMPERATURE_HIGH").size()).isEqualTo(1);
  var alert=mine("HUMIDITY_HIGH").getFirst();
  assertThat(alert.getCooldownKey()).as("the stored key carries no severity").endsWith("|HUMIDITY_HIGH");
  assertThat(alert.getCooldownUntil()).isEqualTo(java.time.LocalDateTime.ofInstant(t0.plusSeconds(5).plusSeconds(600),java.time.ZoneOffset.UTC));
 }

 @Test void sensorOfflineIsItsOwnOptionalAlertTypeWithItsOwnRateLimit(){
  settings.setSensorOfflineEnabled(true);
  settings.setSensorOfflineAfter(Duration.ofSeconds(60));
  settings.setSensorOfflineCooldown(Duration.ofHours(1));
  threshold("SMOKE","ADC_COUNT","300","600",null);
  for(int second=0;second<=50;second+=5) monitoring.evaluate(robot,List.of(smoke("UNAVAILABLE",null)),t0.plusSeconds(second));
  assertThat(mine(EnvironmentMonitoringService.SENSOR_OFFLINE).size()).isZero();
  monitoring.evaluate(robot,List.of(smoke("UNAVAILABLE",null)),t0.plusSeconds(61));
  assertThat(mine(EnvironmentMonitoringService.SENSOR_OFFLINE).size()).isEqualTo(1);
  for(int second=70;second<=600;second+=10) monitoring.evaluate(robot,List.of(smoke("UNAVAILABLE",null)),t0.plusSeconds(second));
  assertThat(mine(EnvironmentMonitoringService.SENSOR_OFFLINE).size())
   .as("a silent sensor does not spam").isEqualTo(1);
  assertThat(mine("SMOKE_DETECTED")).as("an offline sensor never raises a hazardous-reading alert").isEmpty();
 }

 @Test void sensorOfflineStaysSilentWhenTheSwitchIsOff(){
  threshold("SMOKE","ADC_COUNT","300","600",null);
  for(int second=0;second<=600;second+=10) monitoring.evaluate(robot,List.of(smoke("UNAVAILABLE",null)),t0.plusSeconds(second));
  assertThat(mine(null)).isEmpty();
 }

 // ---------- Phase D: REST and authorization ----------

 @Test void theRestSnapshotCarriesEnvironmentForMembersAndIsDeniedToOthers() throws Exception{
  inbound.accept(mqtt.telemetry(),telemetry(boot,1,sample(420,"213","198","27.4","null")).getBytes(),false,0,wire);
  var body=json.readTree(mvc.perform(get("/api/robots/"+robot+"/status").with(jwt().jwt(j->j.subject(owner.toString()))))
   .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data").path("environment");
  assertThat(body.path("sampleAgeMs").asInt()).isEqualTo(420);
  assertThat(body.path("mq2RawAdc").path("status").asText()).isEqualTo("LIVE");
  assertThat(body.path("mq2RawAdc").path("value").asInt()).isEqualTo(213);
  assertThat(body.path("humidityPct").path("status").asText()).isEqualTo("UNAVAILABLE");
  assertThat(body.path("humidityPct").path("value").isNull()).isTrue();
  assertThat(body.path("receivedAt").isTextual()).isTrue();

  var outsider=new TransactionTemplate(manager).execute(tx->{var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");
   a.setFullName("Outsider");a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());
   return accounts.saveAndFlush(a).getAccountId();});
  mvc.perform(get("/api/robots/"+robot+"/status").with(jwt().jwt(j->j.subject(outsider.toString())))).andExpect(status().isForbidden());
  mvc.perform(get("/api/houses/"+house+"/robots/status").with(jwt().jwt(j->j.subject(outsider.toString())))).andExpect(status().isForbidden());
  mvc.perform(get("/api/robots/"+robot+"/status")).andExpect(status().isUnauthorized());
 }

 @Test void anEnvironmentAlertOnlyReachesTheOwningHouse(){
  threshold("HUMIDITY","PERCENT","30","60",null);
  Long other=new TransactionTemplate(manager).execute(tx->{
   var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName("Other owner");
   a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());accounts.saveAndFlush(a);
   var h=new House();h.setOwnerAccount(a);h.setHouseName("Other house");h.setStatus("ACTIVE");houses.saveAndFlush(h);
   var m=new HouseMember();m.setHouse(h);m.setAccount(a);m.setRole(MemberRole.OWNER);m.setStatus(MemberStatus.ACTIVE);
   m.setDisplayName("Other");members.saveAndFlush(m);
   return h.getHouseId();});
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(5));
  var alert=mine("HUMIDITY_HIGH").getFirst();
  assertThat(houseOf(alert.getAlertId())).isEqualTo(house);
  assertThat(recipientHouses(alert.getAlertId()))
   .as("no recipient outside the robot's House").containsOnly(house).doesNotContain(other);
  assertThat(monitoring.episodes(other,robot)).isEmpty();
 }

 // ---------- ENV-06A Fix 1: absent vs explicit null environment ----------

 @Test void aRobotThatOnlyEverPublishesNullEnvironmentReportsUnavailableNotMissingSource(){
  // This is exactly the post-restart case: the Backend has no memory, and every sample the robot
  // sends has environment:null. A present-but-null key proves the source exists.
  inbound.accept(mqtt.telemetry(),telemetry(boot,1,"null").getBytes(),false,0,wire);
  var env=status.status(owner,robot).environment();
  assertThat(env).as("explicit null is an environment source with no usable sample").isNotNull();
  assertThat(env.sampleAgeMs()).isNull();
  assertThat(List.of(env.mq2RawAdc().status(),env.mq135RawAdc().status(),env.temperatureC().status(),env.humidityPct().status()))
   .containsOnly("UNAVAILABLE");
  assertThat(env.mq2RawAdc().value()).as("null is never turned into 0").isNull();
  inbound.accept(mqtt.telemetry(),telemetry(boot,2,"null").getBytes(),false,0,wire);
  assertThat(status.status(owner,robot).environment()).isNotNull();
 }

 @Test void aPayloadWithoutTheEnvironmentKeyLeavesRobotStatusIntactAndClaimsNoSource(){
  inbound.accept(mqtt.telemetry(),telemetry(boot,1,null).getBytes(),false,0,wire);
  var view=status.status(owner,robot);
  assertThat(view.environment()).as("absent key means the robot has no environment source").isNull();
  assertThat(view.online()).isTrue();
  assertThat(view.batteryMillivolts()).isEqualTo(7500);
 }

 @Test void anObjectThenNullDowngradesToUnavailableAndOutOfOrderSamplesCannotRestoreIt(){
  inbound.accept(mqtt.telemetry(),telemetry(boot,5,sample(100,"213","198","27.4","61.0")).getBytes(),false,0,wire);
  assertThat(status.status(owner,robot).environment().mq2RawAdc().status()).isEqualTo("LIVE");
  inbound.accept(mqtt.telemetry(),telemetry(boot,6,"null").getBytes(),false,0,wire);
  var env=status.status(owner,robot).environment();
  assertThat(env.mq2RawAdc().status()).isEqualTo("UNAVAILABLE");
  assertThat(env.mq2RawAdc().value()).isNull();
  // A replayed older sample must not resurrect the reading it used to carry.
  inbound.accept(mqtt.telemetry(),telemetry(boot,5,sample(100,"999","198","27.4","61.0")).getBytes(),false,0,wire);
  inbound.accept(mqtt.telemetry(),telemetry(boot,3,sample(100,"888","198","27.4","61.0")).getBytes(),false,0,wire);
  assertThat(status.status(owner,robot).environment().mq2RawAdc().status()).isEqualTo("UNAVAILABLE");
  // A genuinely newer object sample does restore it.
  inbound.accept(mqtt.telemetry(),telemetry(boot,7,sample(100,"314","198","27.4","61.0")).getBytes(),false,0,wire);
  assertThat(status.status(owner,robot).environment().mq2RawAdc().value()).isEqualByComparingTo("314");
 }

 @Test void anUnavailableSampleFromAnExplicitNullNeitherActivatesNorRecovers(){
  threshold("HUMIDITY","PERCENT","30","60",null);
  // What RobotTelemetryService derives from environment:null is exactly this reading.
  monitoring.evaluate(robot,List.of(humidity("UNAVAILABLE",null)),t0);
  monitoring.evaluate(robot,List.of(humidity("UNAVAILABLE",null)),t0.plusSeconds(30));
  assertThat(episode()).isNull();
  assertThat(humidityAlerts()).isZero();
 }

 // ---------- ENV-06A Fix 2: debounce needs one unbroken chain of valid observations ----------

 @Test void aStaleGapInsideTheDebounceWindowRestartsItInsteadOfCompletingIt(){
  threshold("HUMIDITY","PERCENT","30","60",null);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(2));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.PENDING);
  // 30 s of stale data: the sensor was not actually observed to be abnormal during this time.
  for(int second=5;second<=32;second+=3) monitoring.evaluate(robot,List.of(humidity("STALE","900")),t0.plusSeconds(second));
  assertThat(episode().getState()).as("losing the chain returns the episode to NORMAL").isEqualTo(EnvironmentEpisode.NORMAL);
  assertThat(episode().getFirstBreachAt()).isNull();
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(35));
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(36));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.PENDING);
  assertThat(humidityAlerts()).as("2 s + 1 s of real breach must never add up to the 5 s debounce").isZero();
 }

 @Test void aNullReadingBetweenTwoBreachesDoesNotCarryTheElapsedTimeForward(){
  threshold("HUMIDITY","PERCENT","30","60",null);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0);
  monitoring.evaluate(robot,List.of(humidity("UNAVAILABLE",null)),t0.plusSeconds(1));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.NORMAL);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(2));
  // Without the fix, firstBreachAt would still be t0 and this sample would activate at t0+5.
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(5));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.PENDING);
  assertThat(humidityAlerts()).isZero();
  // The window completes only 5 s after the breach chain actually restarted.
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(7));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.ACTIVE);
  assertThat(humidityAlerts()).isEqualTo(1);
 }

 @Test void aRestartDuringPendingWithNoObservationsInBetweenRestartsTheWindow(){
  threshold("HUMIDITY","PERCENT","30","60",null);
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0);
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.PENDING);
  assertThat(episode().getLastObservedAt()).isNotNull();
  // The Backend is down for 10 minutes: the row survives but nothing observed the sensor. The next
  // sample must not be treated as the end of a 10-minute-long breach.
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(600));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.PENDING);
  assertThat(humidityAlerts()).as("a gap nobody watched cannot complete the debounce").isZero();
  // From the restarted window, a continuous chain still activates normally.
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(603));
  assertThat(humidityAlerts()).isZero();
  monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(606));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.ACTIVE);
  assertThat(humidityAlerts()).isEqualTo(1);
 }

 @Test void anUnbrokenFiveSecondBreachStillRaisesExactlyOneAlert(){
  threshold("HUMIDITY","PERCENT","30","60",null);
  for(int second=0;second<=5;second++) monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(second));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.ACTIVE);
  assertThat(humidityAlerts()).isEqualTo(1);
  assertThat(episode().getLastObservedAt()).isEqualTo(java.time.LocalDateTime.ofInstant(t0.plusSeconds(5),java.time.ZoneOffset.UTC));
 }

 @Test void anActiveEpisodeNeverRecoversThroughStaleOrUnavailableDataHoweverLong(){
  threshold("HUMIDITY","PERCENT","30","60",null);
  for(int second=0;second<=5;second++) monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(second));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.ACTIVE);
  for(int second=6;second<=300;second+=6) monitoring.evaluate(robot,List.of(humidity("STALE","10")),t0.plusSeconds(second));
  assertThat(episode().getState()).as("silence is not evidence the hazard ended").isEqualTo(EnvironmentEpisode.ACTIVE);
  assertThat(episode().getRecoverySince()).isNull();
  for(int second=306;second<=320;second+=2) monitoring.evaluate(robot,List.of(humidity("UNAVAILABLE",null)),t0.plusSeconds(second));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.ACTIVE);
  // Only real measurements close it.
  monitoring.evaluate(robot,List.of(humidity("LIVE","10")),t0.plusSeconds(330));
  monitoring.evaluate(robot,List.of(humidity("LIVE","10")),t0.plusSeconds(341));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.RECOVERED);
 }

 @Test void theCooldownStillHoldsAcrossBrokenChainsAndRestartedWindows(){
  threshold("HUMIDITY","PERCENT","30","60",null);
  for(int second=0;second<=5;second++) monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(second));
  assertThat(humidityAlerts()).isEqualTo(1);
  monitoring.evaluate(robot,List.of(humidity("LIVE","10")),t0.plusSeconds(6));
  monitoring.evaluate(robot,List.of(humidity("LIVE","10")),t0.plusSeconds(17));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.RECOVERED);
  // A second episode inside the 600 s cooldown: ACTIVE for the user, no duplicate notification.
  for(int second=100;second<=106;second++) monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(second));
  assertThat(episode().getState()).isEqualTo(EnvironmentEpisode.ACTIVE);
  assertThat(humidityAlerts()).isEqualTo(1);
  monitoring.evaluate(robot,List.of(humidity("LIVE","10")),t0.plusSeconds(120));
  monitoring.evaluate(robot,List.of(humidity("LIVE","10")),t0.plusSeconds(131));
  // Past the cooldown, a fresh unbroken chain notifies again.
  for(int second=700;second<=706;second++) monitoring.evaluate(robot,List.of(humidity("LIVE","40")),t0.plusSeconds(second));
  assertThat(humidityAlerts()).isEqualTo(2);
 }

 @Test void monitoringIgnoresAnUnknownRobotAndARobotWithoutAHouse(){
  threshold("HUMIDITY","PERCENT","30","60",null);
  monitoring.evaluate(999999L,List.of(humidity("LIVE","40")),t0);
  monitoring.evaluate(null,List.of(humidity("LIVE","40")),t0);
  monitoring.evaluate(robot,List.of(),t0);
  assertThat(mine(null)).isEmpty();
  assertThat(episodes.findByHouseHouseIdAndRobotRobotIdOrderByMetric(house,robot)).isEmpty();
 }
}
