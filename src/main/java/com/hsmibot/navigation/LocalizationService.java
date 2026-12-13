package com.hsmibot.navigation;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.navigation.NavigationDtos.*;
import com.hsmibot.realtime.HouseRealtimePublisher;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.robot.service.RobotModeGuard;
import com.hsmibot.robot.service.TeleopService;
import com.hsmibot.workflow.mqtt.MqttContract;
import com.hsmibot.workflow.mqtt.MqttSettings;
import com.hsmibot.workflow.mqtt.MqttWire;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.JsonNode;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

/**
 * Initial pose and localization confirmation over the Robot operations channel. Requests live only in memory
 * (bounded); an ACK reports what the Robot did and never makes localization READY by itself.
 */
@Service
public class LocalizationService {
 private static final Logger log=LoggerFactory.getLogger(LocalizationService.class);
 static final int MAX_REQUESTS=256;
 static final long EXPIRY_SECONDS=10;
 static final Duration ACK_WAIT=Duration.ofSeconds(15);
 private record Entry(String requestId,String operation,Long houseId,Long robotId,Instant sentAt,String status,
                      String code,Instant observedAt,boolean alert,JsonNode result){}
 private final HouseAccess access; private final RobotRepository robots; private final MissionRepository missions;
 private final TeleopService teleop; private final MapGoalValidator goals; private final MqttSettings mqtt; private final MqttContract contract;
 private final ObjectProvider<MqttWire> wires; private final HouseRealtimePublisher realtime; private final JsonMapper json; private final Clock clock;
 private final RobotModeGuard modes;
 private final LinkedHashMap<String,Entry> requests=new LinkedHashMap<>(){
  @Override protected boolean removeEldestEntry(Map.Entry<String,Entry> eldest){return size()>MAX_REQUESTS;}
 };
 public LocalizationService(HouseAccess access,RobotRepository robots,MissionRepository missions,TeleopService teleop,MapGoalValidator goals,
   MqttSettings mqtt,MqttContract contract,ObjectProvider<MqttWire> wires,HouseRealtimePublisher realtime,JsonMapper json,Clock clock,RobotModeGuard modes){
  this.access=access;this.robots=robots;this.missions=missions;this.teleop=teleop;this.goals=goals;this.mqtt=mqtt;this.contract=contract;
  this.wires=wires;this.realtime=realtime;this.json=json;this.clock=clock;this.modes=modes;
 }

 @Transactional(readOnly=true) public LocalizationRequestView initialPose(Long accountId,Long houseId,Long robotId,InitialPoseRequest req){
  access.owner(accountId,houseId);robot(houseId,robotId);modes.requireNavigation(robotId);
  var goal=goals.validate(houseId,robotId,req.mapId(),req.x(),req.y(),req.yaw());var map=goal.map();
  var params=json.createObjectNode();
  params.putObject("map").put("name",map.getRobotMapKey()).put("resolution",map.getResolution().doubleValue())
    .put("originX",map.getOriginX().doubleValue()).put("originY",map.getOriginY().doubleValue()).put("width",map.getWidth()).put("height",map.getHeight());
  params.put("x",goal.x()).put("y",goal.y()).put("yaw",goal.yaw()).put("saveAsStart",Boolean.TRUE.equals(req.saveAsStart()));
  return send(houseId,robotId,"SET_INITIAL_POSE",params);
 }
 @Transactional(readOnly=true) public LocalizationRequestView confirm(Long accountId,Long houseId,Long robotId){
  access.owner(accountId,houseId);robot(houseId,robotId);modes.requireNavigation(robotId);
  return send(houseId,robotId,"CONFIRM_LOCALIZATION",json.createObjectNode());
 }
 /**
  * Asks the idle Robot to restart its connection process. The host Mode Manager restarts that
  * process; this does not move the robot and is refused while a Mission or Teleop is active.
  */
 @Transactional(readOnly=true) public LocalizationRequestView restartGateway(Long accountId,Long houseId,Long robotId){
  access.owner(accountId,houseId);robot(houseId,robotId);
  return send(houseId,robotId,"RESTART_GATEWAY",json.createObjectNode());
 }
 /** The Robot matches its current scan against its registered map and seeds AMCL there; never START or READY. */
 @Transactional(readOnly=true) public LocalizationRequestView autoLocalize(Long accountId,Long houseId,Long robotId){
  access.owner(accountId,houseId);robot(houseId,robotId);modes.requireNavigation(robotId);
  return send(houseId,robotId,"AUTO_LOCALIZE",json.createObjectNode());
 }
 public LocalizationRequestView locateAlert(Long houseId,Long robotId,Instant eventAt){
  robot(houseId,robotId);modes.requireNavigation(robotId);
  return send(houseId,robotId,"AUTO_LOCALIZE",json.createObjectNode().put("purpose","ALERT").put("eventAt",eventAt.toString()));
 }
 /** The Gateway may use the in-progress stationary Mission match without starting a second match. */
 public LocalizationRequestView locateAlertDuringPreparation(Long houseId,Long robotId,Instant eventAt){
  robot(houseId,robotId);modes.requireNavigation(robotId);
  if(teleop.controlActive(robotId))throw error(409,"TELEOP_ACTIVE","Robot đang được điều khiển Teleop.");
  return publish(houseId,robotId,"AUTO_LOCALIZE",json.createObjectNode().put("purpose","ALERT").put("eventAt",eventAt.toString()));
 }
 public Optional<JsonNode> alertLocationResult(String requestId){
  synchronized(requests){
   var entry=requests.get(requestId);
   return entry!=null && entry.alert()?Optional.ofNullable(entry.result()):Optional.empty();
  }
 }
 @Transactional(readOnly=true) public LocalizationRequestView get(Long accountId,Long houseId,Long robotId,String requestId){
  access.member(accountId,houseId);robot(houseId,robotId);
  Entry e;synchronized(requests){e=requests.get(requestId);}
  if(e==null||!e.houseId().equals(houseId)||!e.robotId().equals(robotId))throw error(404,"LOCALIZATION_REQUEST_NOT_FOUND","Không tìm thấy yêu cầu localization.");
  return view(e);
 }
 /** The registry view of one request; empty when unknown or evicted. Callers check House scope themselves. */
 public Optional<LocalizationRequestView> find(String requestId){
  Entry e;synchronized(requests){e=requests.get(requestId);}
  return Optional.ofNullable(e).map(this::view);
 }
 /** Unknown, malformed, retained or QoS 0 ACKs are dropped; the first ACK of a request wins. */
 public void acceptAck(byte[] payload,boolean retained,int qos){
  if(retained||qos!=1||payload==null)return;
  final tools.jackson.databind.JsonNode n;
  try{n=contract.operationAck(payload);}catch(ApiException e){log.warn("Invalid OPERATION_ACK discarded");return;}
  String id=n.path("requestId").asText();boolean accepted=n.path("accepted").asBoolean();
  Instant observed=Instant.parse(n.path("observedAt").asText());
  Entry updated;
  synchronized(requests){
   var e=requests.get(id);
   if(e==null||!e.operation().equals(n.path("operation").asText())||!"SENT".equals(e.status())
       ||(e.alert() && !"SENT".equals(view(e).status()))
       ||(accepted && e.alert()!=n.has("result")))return;
   updated=new Entry(id,e.operation(),e.houseId(),e.robotId(),e.sentAt(),accepted?"ACCEPTED":"REJECTED",
       n.path("status").asText(),observed,e.alert(),n.get("result"));
   requests.put(id,updated);
  }
  realtime.operationAck(updated.houseId(),updated.robotId(),id,updated.operation(),accepted,updated.code(),observed);
 }

 private LocalizationRequestView send(Long houseId,Long robotId,String operation,tools.jackson.databind.JsonNode params){
  if(missions.existsByRobotRobotIdAndStatusIn(robotId,MissionExecutionService.EXECUTING))throw error(409,"ROBOT_BUSY","Robot đang chạy Mission.");
  if(teleop.controlActive(robotId))throw error(409,"TELEOP_ACTIVE","Robot đang được điều khiển Teleop.");
  return publish(houseId,robotId,operation,params);
 }
 /**
  * Publishes one OPERATION into the shared in-memory registry, so its ACK is readable through
  * GET .../localization/requests/{requestId}. Callers own their admission checks.
  */
 public LocalizationRequestView publish(Long houseId,Long robotId,String operation,tools.jackson.databind.JsonNode params){
  var wire=wires.getIfAvailable();
  if(!mqtt.isEnabled()||!Objects.equals(mqtt.getRobotDatabaseId(),robotId)||wire==null||!wire.ready())
   throw error(503,"ROBOT_OPERATION_UNAVAILABLE","Kênh MQTT tới Robot chưa sẵn sàng.");
  var sentAt=clock.instant().truncatedTo(ChronoUnit.MILLIS);var id=UUID.randomUUID().toString();
  var entry=new Entry(id,operation,houseId,robotId,sentAt,"SENT",null,null,
      "AUTO_LOCALIZE".equals(operation)&&"ALERT".equals(params.path("purpose").asText()),null);
  synchronized(requests){requests.put(id,entry);}
  try{wire.publish(mqtt.operations(),contract.operation(id,operation,sentAt,sentAt.plusSeconds(EXPIRY_SECONDS),params),EXPIRY_SECONDS);}
  catch(RuntimeException e){
   synchronized(requests){requests.remove(id);}
   log.warn("Robot operation {} publication failed",operation);
   throw error(503,"ROBOT_OPERATION_UNAVAILABLE","Không thể gửi yêu cầu tới Robot.");
  }
  return view(entry);
 }
 private LocalizationRequestView view(Entry e){
  String status="SENT".equals(e.status())&&!clock.instant().isBefore(e.sentAt().plus(ACK_WAIT))?"EXPIRED":e.status();
  return new LocalizationRequestView(e.requestId(),e.operation(),status,e.code(),e.sentAt(),e.observedAt());
 }
 private void robot(Long houseId,Long robotId){robots.findByRobotIdAndHouseHouseId(robotId,houseId).orElseThrow(()->error(404,"ROBOT_NOT_FOUND","Robot không thuộc House."));}
}
