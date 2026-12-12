package com.hsmibot.navigation;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.House;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.realtime.HouseRealtimePublisher;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.robot.service.TeleopService;
import com.hsmibot.workflow.mqtt.MqttContract;
import com.hsmibot.workflow.mqtt.MqttSettings;
import com.hsmibot.workflow.mqtt.MqttWire;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.json.JsonMapper;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Registry bounds, EXPIRED on read and strict OPERATION_ACK/telemetry localization contract, with no Spring context. */
class LocalizationServiceTest {
 static final long ACCOUNT=1L,HOUSE=10L,ROBOT=7L;
 final JsonMapper json=JsonMapper.builder().build();
 final MqttContract contract=new MqttContract(json);
 final MqttSettings settings=new MqttSettings();
 final MqttWire wire=mock(MqttWire.class);
 final HouseRealtimePublisher realtime=mock(HouseRealtimePublisher.class);
 final MissionRepository missions=mock(MissionRepository.class);
 final TeleopService teleop=mock(TeleopService.class);
 Instant now=Instant.parse("2026-11-10T12:00:00Z");
 final Clock clock=new Clock(){
  public ZoneId getZone(){return ZoneOffset.UTC;}
  public Clock withZone(ZoneId zone){return this;}
  public Instant instant(){return now;}
 };
 LocalizationService service;

 @BeforeEach @SuppressWarnings("unchecked") void setUp(){
  var robots=mock(RobotRepository.class);var house=new House();house.setHouseId(HOUSE);var robot=new Robot();robot.setRobotId(ROBOT);robot.setHouse(house);
  when(robots.findByRobotIdAndHouseHouseId(ROBOT,HOUSE)).thenReturn(Optional.of(robot));
  ObjectProvider<MqttWire> wires=mock(ObjectProvider.class);when(wires.getIfAvailable()).thenReturn(wire);when(wire.ready()).thenReturn(true);
  settings.setEnabled(true);settings.setRobotDatabaseId(ROBOT);
  service=new LocalizationService(mock(HouseAccess.class),robots,missions,teleop,mock(MapGoalValidator.class),settings,contract,wires,realtime,json,clock,mock(com.hsmibot.robot.service.RobotModeGuard.class));
 }
 String confirm(){return service.confirm(ACCOUNT,HOUSE,ROBOT).requestId();}
 byte[] ack(String requestId,String operation,boolean accepted,String status){
  return json.createObjectNode().put("schemaVersion",2).put("type","OPERATION_ACK").put("robotId","hsmibot").put("requestId",requestId)
   .put("operation",operation).put("accepted",accepted).put("status",status).put("observedAt","2026-11-10T12:00:00.300Z").toString().getBytes();
 }
 String status(String id){return service.get(ACCOUNT,HOUSE,ROBOT,id).status();}

 @Test void confirmPublishesAnEmptyParamsOperationWithTenSecondExpiry(){
  var view=service.confirm(ACCOUNT,HOUSE,ROBOT);
  var sent=ArgumentCaptor.forClass(String.class);
  verify(wire).publish(eq(settings.operations()),sent.capture(),eq(10L));
  var n=json.readTree(sent.getValue());
  assertThat(n.propertyNames()).containsExactlyInAnyOrder("schemaVersion","type","robotId","requestId","operation","sentAt","expiresAt","params");
  assertThat(n.path("type").asText()).isEqualTo("OPERATION");assertThat(n.path("operation").asText()).isEqualTo("CONFIRM_LOCALIZATION");
  assertThat(n.path("params").isObject()&&n.path("params").isEmpty()).isTrue();
  assertThat(n.path("requestId").asText()).isEqualTo(view.requestId()).matches(MqttContract.REQUEST_ID);
  assertThat(Duration.between(Instant.parse(n.path("sentAt").asText()),Instant.parse(n.path("expiresAt").asText()))).isEqualTo(Duration.ofSeconds(10));
  assertThat(view.status()).isEqualTo("SENT");assertThat(view.code()).isNull();
 }
 @Test void autoLocalizePublishesAnEmptyParamsOperationAndRecordsItsAck(){
  var view=service.autoLocalize(ACCOUNT,HOUSE,ROBOT);
  var sent=ArgumentCaptor.forClass(String.class);
  verify(wire).publish(eq(settings.operations()),sent.capture(),eq(10L));
  var n=json.readTree(sent.getValue());
  assertThat(n.path("operation").asText()).isEqualTo("AUTO_LOCALIZE");
  assertThat(n.path("params").isObject()&&n.path("params").isEmpty()).isTrue();
  service.acceptAck(ack(view.requestId(),"AUTO_LOCALIZE",false,"AUTO_LOCALIZE_AMBIGUOUS"),false,1);
  var done=service.get(ACCOUNT,HOUSE,ROBOT,view.requestId());
  assertThat(done.status()).isEqualTo("REJECTED");assertThat(done.code()).isEqualTo("AUTO_LOCALIZE_AMBIGUOUS");
 }
 @Test void acceptedAndRejectedAcksUpdateTheRequestAndPublishRealtime(){
  var a=confirm();var b=confirm();
  service.acceptAck(ack(a,"CONFIRM_LOCALIZATION",true,"LOCALIZATION_CONFIRMED"),false,1);
  service.acceptAck(ack(b,"CONFIRM_LOCALIZATION",false,"LOCALIZATION_UNCERTAIN"),false,1);
  var accepted=service.get(ACCOUNT,HOUSE,ROBOT,a);
  assertThat(accepted.status()).isEqualTo("ACCEPTED");assertThat(accepted.code()).isEqualTo("LOCALIZATION_CONFIRMED");
  assertThat(accepted.observedAt()).isEqualTo(Instant.parse("2026-11-10T12:00:00.300Z"));
  assertThat(status(b)).isEqualTo("REJECTED");
  verify(realtime).operationAck(HOUSE,ROBOT,a,"CONFIRM_LOCALIZATION",true,"LOCALIZATION_CONFIRMED",Instant.parse("2026-11-10T12:00:00.300Z"));
  verify(realtime).operationAck(eq(HOUSE),eq(ROBOT),eq(b),eq("CONFIRM_LOCALIZATION"),eq(false),eq("LOCALIZATION_UNCERTAIN"),any());
 }
 @Test void alertLocalizationRequiresAResultAndKeepsItOnTheMatchingRequest(){
  var alert=service.locateAlert(HOUSE,ROBOT,now.minusSeconds(1));
  var manual=service.autoLocalize(ACCOUNT,HOUSE,ROBOT);
  service.acceptAck(ack(alert.requestId(),"AUTO_LOCALIZE",true,"AUTO_LOCALIZE_PUBLISHED"),false,1);
  assertThat(status(alert.requestId())).isEqualTo("SENT");
  for (var request : List.of(alert, manual)) {
   var payload=(tools.jackson.databind.node.ObjectNode) json.readTree(
     ack(request.requestId(),"AUTO_LOCALIZE",true,"ALERT_LOCATION_RESOLVED"));
   payload.putObject("result").put("mapKey","home").put("mapSha256","a".repeat(64))
     .put("x",1.5).put("y",2.0).put("yaw",0.2).put("source","SCAN_MATCHING")
     .put("localizedAt","2026-11-10T12:00:00.200Z");
   service.acceptAck(payload.toString().getBytes(),false,1);
  }
  assertThat(status(alert.requestId())).isEqualTo("ACCEPTED");
  assertThat(service.alertLocationResult(alert.requestId())).hasValueSatisfying(
    result -> assertThat(result.path("source").asText()).isEqualTo("SCAN_MATCHING"));
  assertThat(status(manual.requestId())).isEqualTo("SENT");
 }
 @Test void unknownMismatchedMalformedRetainedAndRepeatedAcksChangeNothing(){
  var id=confirm();
  service.acceptAck(ack(UUID.randomUUID().toString(),"CONFIRM_LOCALIZATION",true,"LOCALIZATION_CONFIRMED"),false,1);
  service.acceptAck(ack(id,"SET_INITIAL_POSE",true,"INITIAL_POSE_PUBLISHED"),false,1);
  service.acceptAck(ack(id,"CONFIRM_LOCALIZATION",true,"LOCALIZATION_CONFIRMED"),true,1);
  service.acceptAck(ack(id,"CONFIRM_LOCALIZATION",true,"LOCALIZATION_CONFIRMED"),false,0);
  service.acceptAck(ack(id.toUpperCase(),"CONFIRM_LOCALIZATION",true,"LOCALIZATION_CONFIRMED"),false,1);
  service.acceptAck("{not json".getBytes(),false,1);
  assertThat(status(id)).isEqualTo("SENT");verifyNoInteractions(realtime);
  service.acceptAck(ack(id,"CONFIRM_LOCALIZATION",false,"NOT_READY"),false,1);
  service.acceptAck(ack(id,"CONFIRM_LOCALIZATION",true,"LOCALIZATION_CONFIRMED"),false,1);
  assertThat(service.get(ACCOUNT,HOUSE,ROBOT,id).code()).as("the first ACK wins").isEqualTo("NOT_READY");
 }
 @Test void aRequestWithoutAckIsExpiredFifteenSecondsAfterSendButALateAckIsStillRecorded(){
  var id=confirm();
  now=now.plusSeconds(14);assertThat(status(id)).isEqualTo("SENT");
  now=now.plusSeconds(1);assertThat(status(id)).isEqualTo("EXPIRED");
  service.acceptAck(ack(id,"CONFIRM_LOCALIZATION",false,"REQUEST_EXPIRED"),false,1);
  assertThat(status(id)).isEqualTo("REJECTED");
 }
 @Test void theRegistryIsBounded(){
  var first=confirm();
  for(int i=0;i<LocalizationService.MAX_REQUESTS;i++)confirm();
  assertThatThrownBy(()->status(first)).isInstanceOf(ApiException.class).hasMessageContaining("localization");
 }
 @Test void otherHousesAndRobotsCannotReadTheRequest(){
  var id=confirm();
  assertThatThrownBy(()->service.get(ACCOUNT,HOUSE,ROBOT+1,id)).isInstanceOf(ApiException.class);
  assertThatThrownBy(()->service.get(ACCOUNT,HOUSE,ROBOT,"missing")).satisfies(e->assertThat(((ApiException)e).code()).isEqualTo("LOCALIZATION_REQUEST_NOT_FOUND"));
 }
 @Test void busyTeleopAndUnavailableChannelRejectBeforePublishing(){
  when(missions.existsByRobotRobotIdAndStatusIn(eq(ROBOT),any())).thenReturn(true);
  assertThatThrownBy(this::confirm).satisfies(e->assertThat(((ApiException)e).code()).isEqualTo("ROBOT_BUSY"));
  when(missions.existsByRobotRobotIdAndStatusIn(eq(ROBOT),any())).thenReturn(false);
  when(teleop.controlActive(ROBOT)).thenReturn(true);
  assertThatThrownBy(this::confirm).satisfies(e->assertThat(((ApiException)e).code()).isEqualTo("TELEOP_ACTIVE"));
  when(teleop.controlActive(ROBOT)).thenReturn(false);
  when(wire.ready()).thenReturn(false);
  assertThatThrownBy(this::confirm).satisfies(e->assertThat(((ApiException)e).code()).isEqualTo("ROBOT_OPERATION_UNAVAILABLE"));
  when(wire.ready()).thenReturn(true);settings.setRobotDatabaseId(ROBOT+1);
  assertThatThrownBy(this::confirm).satisfies(e->assertThat(((ApiException)e).code()).isEqualTo("ROBOT_OPERATION_UNAVAILABLE"));
  settings.setRobotDatabaseId(ROBOT);settings.setEnabled(false);
  assertThatThrownBy(this::confirm).satisfies(e->assertThat(((ApiException)e).code()).isEqualTo("ROBOT_OPERATION_UNAVAILABLE"));
  verify(wire,never()).publish(anyString(),anyString(),anyLong());
 }
 @Test void aFailedPublicationIsNotRegistered(){
  doThrow(new IllegalStateException("MQTT disconnected")).when(wire).publish(anyString(),anyString(),anyLong());
  assertThatThrownBy(this::confirm).satisfies(e->assertThat(((ApiException)e).code()).isEqualTo("ROBOT_OPERATION_UNAVAILABLE"));
 }
 @Test void operationAckContractIsStrict(){
  var valid=new String(ack("3f0c2a8e-6b1d-4c1e-9a55-0d7f1d7f6a01","SET_INITIAL_POSE",true,"INITIAL_POSE_PUBLISHED"));
  assertThat(contract.operationAck(valid.getBytes()).path("status").asText()).isEqualTo("INITIAL_POSE_PUBLISHED");
  for(String bad:List.of(valid.replace("OPERATION_ACK","TELEOP_ACK"),valid.replace("\"schemaVersion\":2","\"schemaVersion\":1"),
    valid.replace("hsmibot","other"),valid.replace("SET_INITIAL_POSE","MOVE"),valid.replace("true","\"true\""),
    valid.replace("INITIAL_POSE_PUBLISHED","published"),valid.replace("2026-11-10T12:00:00.300Z","yesterday"),
    valid.replace("3f0c2a8e","3F0C2A8E"),valid.substring(0,valid.length()-1)+",\"extra\":1}",valid.replace(",\"accepted\":true",""),valid+" {}"))
   assertThatThrownBy(()->contract.operationAck(bad.getBytes())).as(bad).isInstanceOf(ApiException.class);
 }
 String telemetry(String localization){
  return "{\"schemaVersion\":2,\"type\":\"TELEMETRY\",\"robotId\":\"hsmibot\",\"bootId\":\""+"a".repeat(32)+"\",\"sequence\":1,"
   +"\"sentAt\":\"2026-11-10T12:00:00Z\",\"pose\":null,\"batteryMillivolts\":null,\"navigation\":null"+(localization==null?"":",\"localization\":"+localization)+"}";
 }
 @Test void telemetryLocalizationIsOptionalNullableAndStrict(){
  var valid="{\"status\":\"UNVERIFIED\",\"startPose\":\"CONFIGURED\",\"amcl\":\"ACTIVE\",\"ageMs\":400,\"covariance\":{\"x\":0.21,\"y\":0.18,\"yaw\":0.12}}";
  assertThat(contract.telemetry(telemetry(valid).getBytes()).path("localization").path("amcl").asText()).isEqualTo("ACTIVE");
  assertThat(contract.telemetry(telemetry(null).getBytes()).has("localization")).isFalse();
  assertThat(contract.telemetry(telemetry("null").getBytes()).path("localization").isNull()).isTrue();
  assertThat(contract.telemetry(telemetry(valid.replace("{\"x\":0.21,\"y\":0.18,\"yaw\":0.12}","null")).getBytes()).path("localization").path("covariance").isNull()).isTrue();
  for(String bad:List.of(valid.replace("UNVERIFIED","LOST"),valid.replace("CONFIGURED","MISSING"),valid.replace("\"ACTIVE\"","\"ON\""),
    valid.replace("400","60001"),valid.replace("400","-1"),valid.replace("400","4.5"),valid.replace("0.21","-0.1"),valid.replace("0.21","100.5"),
    valid.replace(",\"yaw\":0.12",""),valid.replace("0.12}","0.12,\"z\":1}"),valid.replace(",\"ageMs\":400",""),
    valid.substring(0,valid.length()-1)+",\"extra\":1}","[]","\"READY\"",valid.replace("\"UNVERIFIED\"","null")))
   assertThatThrownBy(()->contract.telemetry(telemetry(bad).getBytes())).as(bad).isInstanceOf(ApiException.class);
 }
}
